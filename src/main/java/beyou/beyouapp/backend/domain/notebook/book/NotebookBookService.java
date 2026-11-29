package beyou.beyouapp.backend.domain.notebook.book;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import beyou.beyouapp.backend.domain.notebook.NotebookOwnership;
import beyou.beyouapp.backend.domain.notebook.NotebookPageRepository;
import beyou.beyouapp.backend.domain.notebook.ai.NotebookTransactions;
import beyou.beyouapp.backend.domain.notebook.book.dto.BookFileUrlDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.BookSearchHitDTO;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSource;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceKind;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceRepository;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceService;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus;
import beyou.beyouapp.backend.domain.notebook.source.PdfTextExtractor;
import beyou.beyouapp.backend.domain.notebook.source.SourceChunkStore;
import beyou.beyouapp.backend.domain.notebook.source.SourceIngestionService;
import beyou.beyouapp.backend.domain.notebook.source.dto.SourceDTO;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import lombok.extern.slf4j.Slf4j;

/**
 * The book reader's server side: the file of a PDF source, where the person is in it, and search.
 *
 * <p>A book is a PDF source with a stored file, nothing more ({@link NotebookSource#hasFile()}).
 * Old PDF sources, read before files were kept, get "attach the file": the same book uploaded
 * again is stored and the source completed from it, keeping every chunk it already has.
 */
@Service
@Slf4j
public class NotebookBookService {

    /** Hits a search in a book returns. */
    public static final int MAX_SEARCH_HITS = 30;
    /** Characters of an excerpt around a search hit. */
    static final int EXCERPT_CHARS = 300;

    private final NotebookOwnership ownership;
    private final NotebookSourceRepository sourceRepository;
    private final NotebookPageRepository pageRepository;
    private final NotebookSourceService sourceService;
    private final SourceIngestionService ingestion;
    private final SourceChunkStore chunkStore;
    private final PdfTextExtractor pdfExtractor;
    private final BookUploads uploads;
    private final BookFileStore files;
    private final BookUrlSigner signer;
    private final NotebookTransactions tx;
    private final String contextPath;

    public NotebookBookService(NotebookOwnership ownership, NotebookSourceRepository sourceRepository,
            NotebookPageRepository pageRepository, NotebookSourceService sourceService,
            SourceIngestionService ingestion, SourceChunkStore chunkStore, PdfTextExtractor pdfExtractor,
            BookUploads uploads, BookFileStore files, BookUrlSigner signer, NotebookTransactions tx,
            @Value("${server.servlet.context-path:}") String contextPath) {
        this.ownership = ownership;
        this.sourceRepository = sourceRepository;
        this.pageRepository = pageRepository;
        this.sourceService = sourceService;
        this.ingestion = ingestion;
        this.chunkStore = chunkStore;
        this.pdfExtractor = pdfExtractor;
        this.uploads = uploads;
        this.files = files;
        this.signer = signer;
        this.tx = tx;
        this.contextPath = contextPath == null ? "" : contextPath.replaceAll("/+$", "");
    }

    /**
     * The file of a PDF source: the book of an old source that was only read, or a replacement for
     * a stored one. It must be the same book, judged by its page count, because the chunks already
     * stored (and the citations pointing at them) name pages of the first one. The source is then
     * completed from the file. Not {@code @Transactional}: the copy and the page count happen
     * outside any transaction, see {@link NotebookSourceService#addPdf}.
     */
    public SourceDTO attach(User user, UUID sourceId, MultipartFile file) {
        record Known(Integer pageCount, Integer lastChunkedPage, long storedBytes) {
        }
        Known known = tx.read(() -> {
            NotebookSource source = pdfSource(user, sourceId);
            long stored = source.getFileSize() == null ? 0 : source.getFileSize();
            uploads.checkQuota(user.getId(), file == null ? 0 : file.getSize(), stored);
            return new Known(source.getPageCount(), chunkStore.state(sourceId).maxPage(), stored);
        });
        BookFileStore.TempFile temp = uploads.receive(file);
        try {
            int pages = pdfExtractor.pageCount(temp.path());
            boolean differs = known.pageCount() != null
                    ? pages != known.pageCount()
                    : known.lastChunkedPage() != null && known.lastChunkedPage() > pages;
            if (differs) {
                throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_PAGES_MISMATCH,
                        "This file has " + pages + " pages, the book read before had " + known.pageCount());
            }
            return tx.write(() -> {
                NotebookSource source = pdfSource(user, sourceId);
                long stored = source.getFileSize() == null ? 0 : source.getFileSize();
                uploads.checkQuota(user.getId(), temp.size(), stored);
                sourceRepository.attachFile(sourceId, temp.size(), temp.sha256(), Instant.now());
                sourceService.storeAfterCommit(temp, user.getId(), sourceId);
                return dto(sourceId);
            });
        } catch (RuntimeException refused) {
            files.discard(temp);
            throw refused;
        }
    }

    /**
     * Runs the complete job again: a book that FAILED, or one that is READY with pages or vectors
     * still missing. One already queued or being read is left alone and answered as it is.
     */
    public SourceDTO complete(User user, UUID sourceId) {
        return tx.write(() -> {
            NotebookSource source = ownership.source(user.getId(), sourceId);
            if (!source.hasFile()) {
                throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING, "This source has no stored file");
            }
            if (source.getStatus() != NotebookSourceStatus.PENDING && source.getStatus() != NotebookSourceStatus.READING) {
                sourceRepository.requeue(sourceId, Instant.now());
                UUID userId = user.getId();
                AfterCommit.run(() -> ingestion.enqueueComplete(sourceId, userId));
            }
            return dto(sourceId);
        });
    }

    /** A signed link the reader loads the book from, good for twelve hours. */
    @Transactional(readOnly = true)
    public BookFileUrlDTO fileUrl(User user, UUID sourceId) {
        NotebookSource source = withFile(user, sourceId);
        BookUrlSigner.Signed signed = signer.sign(source.getId(), user.getId());
        return new BookFileUrlDTO(contextPath + "/notebook/book-files/" + source.getId() + signed.query(),
                signed.expiresAt());
    }

    /**
     * The book behind a signed link. No session: the signature is the proof, checked against the
     * owner the ROW names, so a link minted for another account (or for a source that is gone)
     * opens nothing, and every refusal looks the same.
     */
    @Transactional(readOnly = true)
    public Resource file(UUID sourceId, String exp, String sig) {
        NotebookSource source = sourceRepository.findById(sourceId)
                .filter(s -> signer.isValid(s.getId(), s.getUser().getId(), exp, sig))
                .orElseThrow(() -> new BusinessException(ErrorKey.NOTEBOOK_BOOK_LINK_EXPIRED,
                        "The book link is invalid or expired"));
        Path path = files.path(source.getUser().getId(), source.getId());
        if (!source.hasFile() || !files.exists(source.getUser().getId(), source.getId())) {
            throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING, "The book file is missing");
        }
        return new FileSystemResource(path);
    }

    /** Where the person is in the book. See {@link NotebookSourceRepository#saveReadingPage}. */
    @Transactional
    public void saveReading(User user, UUID sourceId, int page) {
        NotebookSource source = ownership.source(user.getId(), sourceId);
        if (source.getPageCount() != null && page > source.getPageCount()) {
            throw new BusinessException(ErrorKey.INVALID_REQUEST, "The book has " + source.getPageCount() + " pages");
        }
        sourceRepository.saveReadingPage(sourceId, page, Instant.now());
    }

    /**
     * "Search in this book" over the text the server already holds, so the phone and the web find
     * the same pages without downloading the whole PDF. Every word must be on the page (see
     * {@link SourceChunkStore#searchInSource}), in page order, {@value #MAX_SEARCH_HITS} at most.
     */
    @Transactional(readOnly = true)
    public List<BookSearchHitDTO> search(User user, UUID sourceId, String query) {
        ownership.source(user.getId(), sourceId);
        String q = query == null ? "" : query.strip();
        if (q.length() < 2 || q.length() > 200) {
            throw new BusinessException(ErrorKey.INVALID_REQUEST, "Search for 2 to 200 characters");
        }
        return chunkStore.searchInSource(sourceId, q, MAX_SEARCH_HITS).stream()
                .map(c -> new BookSearchHitDTO(c.id(), c.pageNumber(), excerpt(c.content(), q)))
                .toList();
    }

    /**
     * At most {@value #EXCERPT_CHARS} characters of {@code content} around the first word of the
     * query found in it, an ellipsis included where it was cut. The start of the chunk when no
     * word is found as typed (the tsvector matched a form this plain search does not see).
     */
    static String excerpt(String content, String query) {
        String text = content.replaceAll("\\s+", " ").strip();
        if (text.length() <= EXCERPT_CHARS) return text;
        // Room for an ellipsis at either end.
        int window = EXCERPT_CHARS - 2;
        String lower = text.toLowerCase(Locale.ROOT);
        int at = -1;
        for (String word : query.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (word.isEmpty()) continue;
            int found = lower.indexOf(word);
            if (found >= 0 && (at < 0 || found < at)) at = found;
        }
        int start = at < 0 ? 0 : Math.max(0, at - window / 3);
        int end = Math.min(text.length(), start + window);
        start = Math.max(0, end - window);
        String cut = text.substring(start, end).strip();
        return (start > 0 ? "…" + cut : cut) + (end < text.length() ? "…" : "");
    }

    /** A PDF source of this user's; the book routes refuse links and pasted text. */
    private NotebookSource pdfSource(User user, UUID sourceId) {
        NotebookSource source = ownership.source(user.getId(), sourceId);
        if (source.getKind() != NotebookSourceKind.PDF) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "Only a PDF source takes a file");
        }
        return source;
    }

    private NotebookSource withFile(User user, UUID sourceId) {
        NotebookSource source = ownership.source(user.getId(), sourceId);
        if (!source.hasFile()) {
            throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING, "This source has no stored file");
        }
        return source;
    }

    private SourceDTO dto(UUID sourceId) {
        NotebookSource source = sourceRepository.findById(sourceId)
                .orElseThrow(() -> new BusinessException(ErrorKey.NOTEBOOK_SOURCE_NOT_FOUND, "Source not found"));
        return NotebookSourceService.toDto(source, pageRepository.findById(source.getPageId()).orElse(null), false);
    }
}
