package beyou.beyouapp.backend.domain.notebook.source;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import beyou.beyouapp.backend.domain.notebook.book.BookFileStore;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import jakarta.annotation.PreDestroy;
import beyou.beyouapp.backend.monitoring.UserContextLogFilter;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads a new source into chunks, and embeds them when an embedding model is configured.
 *
 * <p>Off the request thread: a 400-page PDF takes longer to read than anyone should wait on a
 * spinner, and the person can keep studying while the row moves from PENDING to READY. The job
 * starts AFTER the request's transaction commits, so the pool never looks for a row that is not
 * there yet.
 *
 * <p>Embedding failures do not fail the source. The chunks are already stored and searchable by
 * full text, which is what retrieval falls back to; a provider outage costs answer quality, not
 * the source.
 *
 * <p>A PDF uploaded from the app is stored ({@code BookFileStore}) and read by {@link #complete}
 * from its file on disk, on a queue of ONE thread of its own. Books are the big jobs (up to 60 MB
 * and 2000 pages), and two of them parsed at once in a 384 MiB heap is how the pod used to be at
 * risk; links and pasted text keep the two-thread pool and never wait behind a book.
 *
 * <p>{@link #complete} is the one job for stored files, and it is idempotent: a source with no
 * chunks is read whole, one whose reading stopped part way (the old 800-page cap) gets only the
 * pages after its last chunked page, and then every chunk still without a vector is embedded.
 * Chunks already stored are never touched, so their ids, which citations saved in the chat point
 * at, stay valid. The upload, "attach the file" to an old source, "retry" and the boot sweep all
 * run it.
 *
 * <p>{@code notebook.ingest.background=false} (the integration-test profile) stops the pools from
 * being used at all, and tests call {@link #ingest} and {@link #complete} themselves, on their own
 * thread, so they can assert on the result without waiting for a thread they do not control.
 */
@Service
@Slf4j
public class SourceIngestionService {

    private static final int THREADS = 2;

    private final SourceWrites writes;
    private final SourceChunkStore chunkStore;
    private final PdfTextExtractor pdfExtractor;
    private final LinkFetcher linkFetcher;
    private final EmbeddingClient embeddingClient;
    private final BookFileStore files;
    private final boolean background;

    private final ExecutorService pool = Executors.newFixedThreadPool(THREADS, runnable -> {
        Thread thread = new Thread(runnable, "notebook-ingest");
        thread.setDaemon(true);
        return thread;
    });

    /** Stored books, one at a time. See the class comment. */
    private final ExecutorService bookPool = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "notebook-book-ingest");
        thread.setDaemon(true);
        return thread;
    });

    public SourceIngestionService(SourceWrites writes, SourceChunkStore chunkStore,
            PdfTextExtractor pdfExtractor, LinkFetcher linkFetcher, EmbeddingClient embeddingClient,
            BookFileStore files, @Value("${notebook.ingest.background:true}") boolean background) {
        this.writes = writes;
        this.chunkStore = chunkStore;
        this.pdfExtractor = pdfExtractor;
        this.linkFetcher = linkFetcher;
        this.embeddingClient = embeddingClient;
        this.files = files;
        this.background = background;
    }

    /**
     * What a link or pasted text job reads. A stored PDF has no payload: its file is on disk, and
     * {@link #complete} finds it by the source's ids.
     */
    public sealed interface Payload permits TextPayload, LinkPayload {
    }

    public record TextPayload(String text) implements Payload {
    }

    public record LinkPayload(String url) implements Payload {
    }

    /** Queues the job to run once the current transaction commits. */
    public void submit(UUID sourceId, UUID userId, Payload payload) {
        if (!background) return;
        // Off the request thread, so the user id every log line carries is set by hand.
        Runnable job = () -> pool.submit(() -> UserContextLogFilter.withUserId(userId,
                () -> ingest(sourceId, userId, payload)));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    job.run();
                }
            });
        } else {
            job.run();
        }
    }

    /**
     * Queues {@link #complete} on the book thread NOW. Call it only once the file is in place and
     * the row committed: from an afterCommit callback, or with no transaction at all. Not
     * deferred like {@link #submit}, because a synchronization registered from inside another's
     * afterCommit is never called, and the upload's afterCommit is exactly where this runs.
     */
    public void enqueueComplete(UUID sourceId, UUID userId) {
        if (!background) return;
        bookPool.submit(() -> UserContextLogFilter.withUserId(userId, () -> complete(sourceId, userId)));
    }

    /** The book's file could not be put in place after its row committed. */
    public void markFileLost(UUID sourceId) {
        writes.fileLost(sourceId, ErrorKey.NOTEBOOK_SOURCE_UNREADABLE.name());
    }

    /** The job itself. Public so the integration tests can run it on their own thread. */
    public void ingest(UUID sourceId, UUID userId, Payload payload) {
        try {
            if (!writes.progress(sourceId, NotebookSourceStatus.READING, 1)) return;
            List<TextChunker.PageText> pages;
            Integer pageCount = null;
            switch (payload) {
                case TextPayload text -> pages = List.of(new TextChunker.PageText(null, text.text()));
                case LinkPayload link -> {
                    LinkFetcher.Fetched fetched = linkFetcher.fetch(link.url());
                    if (fetched.isPdf()) {
                        PdfTextExtractor.Extracted extracted = readPdf(sourceId, fetched.pdf());
                        pages = extracted.pages();
                        pageCount = extracted.pageCount();
                    } else {
                        if (fetched.title() != null) writes.retitle(sourceId, fetched.title());
                        pages = List.of(new TextChunker.PageText(null, fetched.text()));
                    }
                }
            }
            List<TextChunker.Chunk> chunks = TextChunker.chunk(pages);
            if (chunks.isEmpty()) {
                throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "Nothing readable in the source");
            }
            List<UUID> ids = chunkStore.insert(sourceId, userId, chunks);
            if (!writes.progress(sourceId, NotebookSourceStatus.READING, 55)) return;
            embed(sourceId, ids, chunks);
            int chars = chunks.stream().mapToInt(c -> c.content().length()).sum();
            writes.ready(sourceId, pageCount, chars);
        } catch (BusinessException expected) {
            log.info("Notebook source {} failed: {}", sourceId, expected.getErrorKey());
            writes.failed(sourceId, expected.getErrorKey().name());
        } catch (RuntimeException unexpected) {
            log.warn("Notebook source {} failed unexpectedly", sourceId, unexpected);
            writes.failed(sourceId, ErrorKey.NOTEBOOK_SOURCE_UNREADABLE.name());
        }
    }

    /**
     * Reads a stored book into chunks, or the part of it that is missing, then embeds every chunk
     * still without a vector. See the class comment. Public so the integration tests can run it
     * on their own thread.
     */
    public void complete(UUID sourceId, UUID userId) {
        try {
            if (!writes.progress(sourceId, NotebookSourceStatus.READING, 1)) return;
            Path file = files.path(userId, sourceId);
            if (!Files.isRegularFile(file)) {
                throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING, "The stored book is gone");
            }
            SourceChunkStore.ChunkState state = chunkStore.state(sourceId);
            boolean fresh = state.count() == 0;
            // After the last page that has chunks. A source whose chunks carry no page (it cannot
            // happen for a PDF, but the column allows it) gets nothing new, only its vectors.
            int fromPage = fresh ? 1 : state.maxPage() == null ? Integer.MAX_VALUE : state.maxPage() + 1;
            int firstPage = fromPage;
            int[] lastReported = {0};
            PdfTextExtractor.Extracted extracted = pdfExtractor.extract(file, fromPage, page -> {
                if (page - lastReported[0] >= 10) {
                    lastReported[0] = page;
                    writes.progress(sourceId, NotebookSourceStatus.READING, Math.min(50, 1 + (page - firstPage) / 4));
                }
            });
            int firstOrdinal = fresh ? 0 : state.maxOrdinal() + 1;
            List<TextChunker.Chunk> chunks = TextChunker.chunk(extracted.pages(), firstOrdinal,
                    TextChunker.MAX_CHUNKS - state.count());
            if (fresh && chunks.isEmpty()) {
                throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "Nothing readable in the source");
            }
            if (!chunks.isEmpty()) {
                chunkStore.insert(sourceId, userId, chunks);
            }
            if (!writes.progress(sourceId, NotebookSourceStatus.READING, 55)) return;
            embedMissing(sourceId);
            writes.ready(sourceId, extracted.pageCount(), chunkStore.totalChars(sourceId));
        } catch (BusinessException expected) {
            log.info("Notebook book {} failed: {}", sourceId, expected.getErrorKey());
            writes.failed(sourceId, expected.getErrorKey().name());
        } catch (RuntimeException unexpected) {
            log.warn("Notebook book {} failed unexpectedly", sourceId, unexpected);
            writes.failed(sourceId, ErrorKey.NOTEBOOK_SOURCE_UNREADABLE.name());
        }
    }

    private PdfTextExtractor.Extracted readPdf(UUID sourceId, byte[] bytes) {
        int[] lastReported = {0};
        return pdfExtractor.extract(bytes, page -> {
            // Extraction is the first half of the bar. Reported every ten pages, not every page:
            // a write per page of a long book is a transaction per page for a progress bar.
            if (page - lastReported[0] >= 10) {
                lastReported[0] = page;
                writes.progress(sourceId, NotebookSourceStatus.READING, Math.min(50, 1 + page / 4));
            }
        });
    }

    /**
     * Embeds every chunk of the source that has no vector yet, new ones and those an earlier run
     * left behind when the provider went down. Same failure rule as {@link #embed}.
     */
    private void embedMissing(UUID sourceId) {
        if (!embeddingClient.enabled()) return;
        List<SourceChunkStore.PendingEmbedding> pending = chunkStore.withoutEmbedding(sourceId);
        int batch = embeddingClient.batchSize();
        try {
            for (int from = 0; from < pending.size(); from += batch) {
                int to = Math.min(pending.size(), from + batch);
                List<SourceChunkStore.PendingEmbedding> slice = pending.subList(from, to);
                List<float[]> vectors = embeddingClient.embed(slice.stream().map(SourceChunkStore.PendingEmbedding::content).toList());
                chunkStore.setEmbeddings(slice.stream().map(SourceChunkStore.PendingEmbedding::id).toList(),
                        vectors, embeddingClient.model());
                writes.progress(sourceId, NotebookSourceStatus.READING, 55 + (44 * to) / pending.size());
            }
        } catch (RuntimeException providerDown) {
            log.warn("Embedding book {} stopped part way, full-text search covers the rest: {}",
                    sourceId, providerDown.getMessage());
        }
    }

    private void embed(UUID sourceId, List<UUID> ids, List<TextChunker.Chunk> chunks) {
        if (!embeddingClient.enabled()) return;
        int batch = embeddingClient.batchSize();
        try {
            for (int from = 0; from < chunks.size(); from += batch) {
                int to = Math.min(chunks.size(), from + batch);
                List<String> inputs = chunks.subList(from, to).stream().map(TextChunker.Chunk::content).toList();
                List<float[]> vectors = embeddingClient.embed(inputs);
                chunkStore.setEmbeddings(ids.subList(from, to), vectors, embeddingClient.model());
                writes.progress(sourceId, NotebookSourceStatus.READING, 55 + (44 * to) / chunks.size());
            }
        } catch (RuntimeException providerDown) {
            // See the class comment: the source stays usable through full-text search.
            log.warn("Embedding source {} stopped part way, full-text search covers the rest: {}",
                    sourceId, providerDown.getMessage());
        }
    }

    /**
     * Sources a restart caught half-read. One with a stored file is read again by {@link #complete},
     * which picks up after what was already chunked. One without (a link, pasted text, or a PDF
     * added before files were kept) had its bytes die with the process, so it is marked FAILED with
     * a key that tells the person to add it again.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterrupted() {
        List<Object[]> resumable = writes.interruptedWithFile();
        int count = writes.failInterrupted(ErrorKey.NOTEBOOK_SOURCE_INTERRUPTED.name());
        if (count > 0) {
            log.info("Marked {} notebook source(s) interrupted by the restart", count);
        }
        for (Object[] row : resumable) {
            enqueueComplete((UUID) row[0], (UUID) row[1]);
        }
        if (!resumable.isEmpty()) {
            log.info("Resuming {} stored book(s) interrupted by the restart", resumable.size());
        }
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
        bookPool.shutdownNow();
    }
}
