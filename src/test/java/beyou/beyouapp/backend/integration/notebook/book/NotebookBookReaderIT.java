package beyou.beyouapp.backend.integration.notebook.book;

import static beyou.beyouapp.backend.integration.notebook.book.BookFixtures.book;
import static beyou.beyouapp.backend.integration.notebook.book.BookFixtures.newUser;
import static beyou.beyouapp.backend.integration.notebook.book.BookFixtures.upload;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import beyou.beyouapp.backend.domain.notebook.NotebookPageService;
import beyou.beyouapp.backend.domain.notebook.ai.NotebookLlm;
import beyou.beyouapp.backend.domain.notebook.book.BookFileStore;
import beyou.beyouapp.backend.domain.notebook.book.BookHighlightService;
import beyou.beyouapp.backend.domain.notebook.book.BookOrphanSweep;
import beyou.beyouapp.backend.domain.notebook.book.BookUploads;
import beyou.beyouapp.backend.domain.notebook.book.BookUrlSigner;
import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;
import beyou.beyouapp.backend.domain.notebook.book.NotebookBookService;
import beyou.beyouapp.backend.domain.notebook.book.dto.BookFileUrlDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.BookSearchHitDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.CreateHighlightRequestDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.HighlightDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.RectDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.UpdateHighlightRequestDTO;
import beyou.beyouapp.backend.domain.notebook.dto.CreateTopicRequestDTO;
import beyou.beyouapp.backend.domain.notebook.source.EmbeddingClient;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSource;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceRepository;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceService;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus;
import beyou.beyouapp.backend.domain.notebook.source.SourceChunkStore;
import beyou.beyouapp.backend.domain.notebook.source.SourceIngestionService;
import beyou.beyouapp.backend.domain.notebook.source.SourceWrites;
import beyou.beyouapp.backend.domain.notebook.source.dto.AddTextRequestDTO;
import beyou.beyouapp.backend.domain.notebook.source.dto.SourceDTO;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import beyou.beyouapp.backend.user.UserService;

/**
 * The book reader's server side against a real Postgres and a real disk: the stored file, the
 * signed link with its byte ranges, highlights, the reading position, search, and every way a
 * book leaves the disk again.
 *
 * <p>MockMvc runs WITH the security filters here, so the signed route is proven open to a caller
 * with no session, and the rest of /notebook proven closed. Not {@code @Transactional}: the file
 * is moved into place after the row commits, which a test transaction would never do.
 */
@AutoConfigureMockMvc
class NotebookBookReaderIT extends AbstractIntegrationTest {

    // The same overrides as NotebookBookAiIT, so the two share one application context.
    @MockitoBean private NotebookLlm llm;
    @MockitoBean private EmbeddingClient embeddingClient;

    @Autowired private MockMvc mockMvc;
    @Autowired private NotebookPageService pageService;
    @Autowired private NotebookSourceService sourceService;
    @Autowired private NotebookBookService bookService;
    @Autowired private BookHighlightService highlightService;
    @Autowired private SourceIngestionService ingestionService;
    @Autowired private SourceWrites writes;
    @Autowired private NotebookSourceRepository sourceRepository;
    @Autowired private SourceChunkStore chunkStore;
    @Autowired private BookFileStore files;
    @Autowired private BookUrlSigner signer;
    @Autowired private BookOrphanSweep orphanSweep;
    @Autowired private UserRepository userRepository;
    @Autowired private UserService userService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private User user;
    private UUID topicId;

    @BeforeEach
    void seed() {
        user = newUser(userRepository, "book-reader");
        topicId = topic(user, "Networks");
    }

    // ----------------------------------------------------------------- upload

    @Test
    void anUploadedPdfIsStoredAndReadFromItsFile() throws Exception {
        byte[] pdf = book(3);

        SourceDTO added = sourceService.addPdf(user, topicId, upload("tcp.pdf", pdf));

        assertThat(added.hasFile()).isTrue();
        assertThat(added.fileSize()).isEqualTo(pdf.length);
        assertThat(added.fileSha256()).hasSize(64);
        assertThat(Files.readAllBytes(files.path(user.getId(), added.id()))).isEqualTo(pdf);

        ingestionService.complete(added.id(), user.getId());

        NotebookSource read = sourceRepository.findById(added.id()).orElseThrow();
        assertThat(read.getStatus()).isEqualTo(NotebookSourceStatus.READY);
        assertThat(read.getPageCount()).isEqualTo(3);
        assertThat(chunkStore.forSource(added.id())).extracting(SourceChunkStore.StoredChunk::pageNumber)
                .containsExactly(1, 2, 3);
    }

    @Test
    void anUploadPastTheQuotaIsRefusedAndNothingIsStored() throws Exception {
        SourceDTO first = sourceService.addPdf(user, topicId, upload("first.pdf", book(1)));
        // The account already holds just under a gigabyte of books.
        jdbc.update("UPDATE notebook_sources SET file_size = ? WHERE id = ?",
                BookUploads.MAX_USER_BYTES - 100, first.id());
        long sources = sourceRepository.countByPageId(topicId);

        assertThatThrownBy(() -> sourceService.addPdf(user, topicId, upload("second.pdf", book(2))))
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(ErrorKey.NOTEBOOK_BOOK_QUOTA_REACHED);
        assertThat(sourceRepository.countByPageId(topicId)).isEqualTo(sources);
    }

    // ------------------------------------------------------------ signed link

    @Test
    void theSignedLinkServesTheBookToACallerWithNoSessionAndAnswersRanges() throws Exception {
        byte[] pdf = book(2);
        SourceDTO added = sourceService.addPdf(user, topicId, upload("tcp.pdf", pdf));

        BookFileUrlDTO link = bookService.fileUrl(user, added.id());
        assertThat(link.url()).startsWith("/api/v1/notebook/book-files/" + added.id() + "?exp=");
        assertThat(link.expiresAt()).isAfter(Instant.now().plusSeconds(11 * 3600));

        MvcResult whole = mockMvc.perform(get(link.url()).contextPath("/api/v1").header("Origin", "http://localhost:3000"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Cache-Control", "private, max-age=3600"))
                .andExpect(header().string("Content-Disposition", Matchers.startsWith("inline")))
                .andExpect(header().string("Access-Control-Expose-Headers", Matchers.allOf(
                        Matchers.containsString("Accept-Ranges"), Matchers.containsString("Content-Range"),
                        Matchers.containsString("Content-Length"))))
                .andReturn();
        assertThat(whole.getResponse().getContentAsByteArray()).isEqualTo(pdf);

        MvcResult part = mockMvc.perform(get(link.url()).contextPath("/api/v1").header("Range", "bytes=0-99"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 0-99/" + pdf.length))
                .andReturn();
        assertThat(part.getResponse().getContentAsByteArray()).hasSize(100)
                .isEqualTo(java.util.Arrays.copyOfRange(pdf, 0, 100));
    }

    @Test
    void aLinkMintedForAnotherAccountExpiredOrTamperedIsRefused() throws Exception {
        SourceDTO added = sourceService.addPdf(user, topicId, upload("tcp.pdf", book(1)));
        User stranger = newUser(userRepository, "book-stranger");
        long future = Instant.now().plusSeconds(3600).getEpochSecond();
        long past = Instant.now().minusSeconds(10).getEpochSecond();
        String genuine = signer.signature(added.id(), user.getId(), future);
        String tampered = (genuine.charAt(0) == 'a' ? 'b' : 'a') + genuine.substring(1);

        for (String query : List.of(
                // The stranger's own valid signature, on the owner's source.
                "?exp=" + future + "&sig=" + signer.signature(added.id(), stranger.getId(), future),
                // The owner's, but past its expiry.
                "?exp=" + past + "&sig=" + signer.signature(added.id(), user.getId(), past),
                "?exp=" + future + "&sig=" + tampered,
                // A later expiry than the one signed.
                "?exp=" + (future + 60) + "&sig=" + genuine,
                "")) {
            mockMvc.perform(get("/api/v1/notebook/book-files/" + added.id() + query).contextPath("/api/v1"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorKey").value("NOTEBOOK_BOOK_LINK_EXPIRED"));
        }
        // The genuine one still works, so the refusals above were about the link.
        mockMvc.perform(get("/api/v1/notebook/book-files/" + added.id() + "?exp=" + future + "&sig=" + genuine)
                .contextPath("/api/v1")).andExpect(status().isOk());
    }

    /**
     * The phone's reader runs in a WebView whose page is file://, so its requests carry
     * {@code Origin: file://} (Android) or {@code Origin: null} (WebKit). The app-wide CORS config
     * refuses both; the signed file has its own, which takes any origin without credentials.
     */
    @Test
    void theSignedLinkAnswersTheWebViewOriginsOfThePhone() throws Exception {
        byte[] pdf = book(2);
        SourceDTO added = sourceService.addPdf(user, topicId, upload("tcp.pdf", pdf));
        String url = bookService.fileUrl(user, added.id()).url();

        for (String origin : List.of("file://", "null")) {
            mockMvc.perform(get(url).contextPath("/api/v1").header("Origin", origin).header("Range", "bytes=0-99"))
                    .andExpect(status().isPartialContent())
                    .andExpect(header().string("Content-Range", "bytes 0-99/" + pdf.length))
                    .andExpect(header().exists("Access-Control-Allow-Origin"))
                    .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"))
                    .andExpect(header().string("Access-Control-Expose-Headers", Matchers.allOf(
                            Matchers.containsString("Accept-Ranges"), Matchers.containsString("Content-Range"),
                            Matchers.containsString("Content-Length"))));
        }

        mockMvc.perform(options(url).contextPath("/api/v1").header("Origin", "null")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "range"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Access-Control-Allow-Origin"))
                .andExpect(header().string("Access-Control-Allow-Headers", Matchers.containsStringIgnoringCase("range")));

        // pdf.js may ask for the size first.
        mockMvc.perform(head(url).contextPath("/api/v1").header("Origin", "file://"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Length", String.valueOf(pdf.length)))
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().exists("Access-Control-Allow-Origin"));

        // The rest of the API keeps its origin rule: a file:// page cannot call it.
        mockMvc.perform(get("/api/v1/notebook/sources/" + added.id() + "/file-url").contextPath("/api/v1")
                        .header("Origin", "file://"))
                .andExpect(status().isForbidden());
    }

    /** The bypass is for the signed GET only; every other book route still wants the JWT. */
    @Test
    void theRestOfTheBookRoutesStillNeedASession() throws Exception {
        SourceDTO added = sourceService.addPdf(user, topicId, upload("tcp.pdf", book(1)));

        int status = mockMvc.perform(get("/api/v1/notebook/sources/" + added.id() + "/file-url").contextPath("/api/v1"))
                .andReturn().getResponse().getStatus();
        assertThat(status).isIn(401, 403);
    }

    @Test
    void aSourceWithNoFileHasNoLinkAndNothingToComplete() {
        SourceDTO text = sourceService.addText(user, topicId, new AddTextRequestDTO("Notes", "Some notes."));

        assertThatThrownBy(() -> bookService.fileUrl(user, text.id()))
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING);
        assertThatThrownBy(() -> bookService.complete(user, text.id()))
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING);
    }

    // ------------------------------------------------------------- highlights

    @Test
    void highlightsAreListedByPageAndEditedByTheirOwnerOnly() throws Exception {
        SourceDTO added = ready(book(3));
        HighlightDTO onThree = highlightService.create(user, added.id(), highlight(3, HighlightColor.BLUE, null));
        HighlightDTO onOne = highlightService.create(user, added.id(), highlight(1, HighlightColor.YELLOW, "why halve?"));

        assertThat(highlightService.list(user, added.id())).extracting(HighlightDTO::id)
                .containsExactly(onOne.id(), onThree.id());
        assertThat(onOne.rects()).containsExactly(new RectDTO(0.1, 0.2, 0.5, 0.03));

        HighlightDTO edited = highlightService.update(user, onOne.id(), new UpdateHighlightRequestDTO(HighlightColor.PINK, ""));
        assertThat(edited.color()).isEqualTo(HighlightColor.PINK);
        assertThat(edited.note()).isNull();

        User stranger = newUser(userRepository, "book-stranger");
        // Someone else's source and highlight read exactly like ones that do not exist.
        assertThatThrownBy(() -> highlightService.list(stranger, added.id()))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_SOURCE_NOT_FOUND);
        assertThatThrownBy(() -> highlightService.create(stranger, added.id(), highlight(1, HighlightColor.GREEN, null)))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_SOURCE_NOT_FOUND);
        assertThatThrownBy(() -> highlightService.update(stranger, onOne.id(), new UpdateHighlightRequestDTO(HighlightColor.GREEN, null)))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_HIGHLIGHT_NOT_FOUND);
        assertThatThrownBy(() -> highlightService.delete(stranger, onOne.id()))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_HIGHLIGHT_NOT_FOUND);
        assertThatThrownBy(() -> bookService.fileUrl(stranger, added.id()))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_SOURCE_NOT_FOUND);

        highlightService.delete(user, onThree.id());
        assertThat(highlightService.list(user, added.id())).extracting(HighlightDTO::id).containsExactly(onOne.id());
    }

    @Test
    void aHighlightNeedsAStoredBookAndAPageInIt() throws Exception {
        SourceDTO added = ready(book(2));
        SourceDTO text = sourceService.addText(user, topicId, new AddTextRequestDTO("Notes", "Some notes."));

        assertThatThrownBy(() -> highlightService.create(user, added.id(), highlight(3, HighlightColor.BLUE, null)))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.INVALID_REQUEST);
        assertThatThrownBy(() -> highlightService.create(user, text.id(), highlight(1, HighlightColor.BLUE, null)))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING);
    }

    // -------------------------------------------------------- reading, search

    @Test
    void theReadingPageIsSavedAndShownOnTheSource() throws Exception {
        SourceDTO added = ready(book(3));

        bookService.saveReading(user, added.id(), 2);

        assertThat(sourceService.list(user, topicId)).filteredOn(s -> s.id().equals(added.id()))
                .singleElement().satisfies(s -> assertThat(s.readingPage()).isEqualTo(2));
        assertThatThrownBy(() -> bookService.saveReading(user, added.id(), 4))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.INVALID_REQUEST);
    }

    /**
     * Ingestion holds the row loaded while the person turns pages. Its status write must not put
     * the reading page back: that is what the targeted UPDATE and @DynamicUpdate are for.
     */
    @Test
    void aStatusWriteFromIngestionDoesNotEraseTheReadingPage() throws Exception {
        SourceDTO added = ready(book(3));
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch saved = new CountDownLatch(1);

        Thread ingestionThread = new Thread(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
            NotebookSource stale = sourceRepository.findById(added.id()).orElseThrow();
            loaded.countDown();
            try {
                saved.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            stale.setProgress(42);
            stale.setUpdatedAt(Instant.now());
        }));
        ingestionThread.start();
        assertThat(loaded.await(5, TimeUnit.SECONDS)).isTrue();
        bookService.saveReading(user, added.id(), 3);
        saved.countDown();
        ingestionThread.join(5000);

        NotebookSource after = sourceRepository.findById(added.id()).orElseThrow();
        assertThat(after.getProgress()).isEqualTo(42);
        assertThat(after.getReadingPage()).isEqualTo(3);
    }

    @Test
    void searchFindsThePagesHoldingEveryWordInPageOrder() throws Exception {
        SourceDTO added = ready(book(6));

        List<BookSearchHitDTO> hits = bookService.search(user, added.id(), "congestion window");

        // Pages 2 and 6 say "doubles the congestion window"; 1 and 5 say "congestion" and "window" too.
        assertThat(hits).extracting(BookSearchHitDTO::pageNumber).containsExactly(1, 2, 5, 6);
        assertThat(hits).allSatisfy(h -> assertThat(h.excerpt()).hasSizeLessThanOrEqualTo(300).containsIgnoringCase("congestion"));
        assertThat(bookService.search(user, added.id(), "acknowledgements")).extracting(BookSearchHitDTO::pageNumber)
                .containsExactly(4);
        assertThatThrownBy(() -> bookService.search(user, added.id(), "a"))
                .extracting(e -> ((BusinessException) e).getErrorKey()).isEqualTo(ErrorKey.INVALID_REQUEST);
    }

    // ------------------------------------------------------- leaving the disk

    @Test
    void deletingTheSourceDeletesItsBook() throws Exception {
        SourceDTO added = sourceService.addPdf(user, topicId, upload("tcp.pdf", book(1)));
        assertThat(files.exists(user.getId(), added.id())).isTrue();

        sourceService.delete(user, added.id());

        assertThat(files.exists(user.getId(), added.id())).isFalse();
    }

    @Test
    void deletingTheAccountDeletesEveryBook() throws Exception {
        SourceDTO one = sourceService.addPdf(user, topicId, upload("one.pdf", book(1)));
        SourceDTO two = sourceService.addPdf(user, topicId, upload("two.pdf", book(1)));
        User owner = userRepository.findById(user.getId()).orElseThrow();

        new TransactionTemplate(transactionManager).executeWithoutResult(s -> userService.deleteUser(owner));

        assertThat(files.exists(user.getId(), one.id())).isFalse();
        assertThat(files.exists(user.getId(), two.id())).isFalse();
        assertThat(Files.exists(files.path(user.getId(), one.id()).getParent())).isFalse();
    }

    /** A page delete cascades its sources in SQL, past the service; the daily sweep takes the files. */
    @Test
    void theSweepDeletesBooksWhoseSourceIsGoneAndKeepsTheRest() throws Exception {
        SourceDTO kept = sourceService.addPdf(user, topicId, upload("kept.pdf", book(1)));
        UUID otherTopic = topic(user, "Old topic");
        SourceDTO orphaned = sourceService.addPdf(user, otherTopic, upload("gone.pdf", book(1)));

        pageService.delete(user, otherTopic);
        assertThat(files.exists(user.getId(), orphaned.id())).isTrue();

        orphanSweep.deleteOrphans();

        assertThat(files.exists(user.getId(), orphaned.id())).isFalse();
        assertThat(files.exists(user.getId(), kept.id())).isTrue();
    }

    /** A restart resumes a book from its file; a source with no file still fails as before. */
    @Test
    void theBootSweepKeepsBooksWithAFileAndFailsTheRest() throws Exception {
        SourceDTO book = sourceService.addPdf(user, topicId, upload("tcp.pdf", book(1)));
        SourceDTO text = sourceService.addText(user, topicId, new AddTextRequestDTO("Half read", "Never finished."));
        writes.progress(book.id(), NotebookSourceStatus.READING, 30);

        ingestionService.failInterrupted();

        assertThat(sourceRepository.findById(book.id()).orElseThrow().getStatus()).isEqualTo(NotebookSourceStatus.READING);
        NotebookSource failed = sourceRepository.findById(text.id()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(NotebookSourceStatus.FAILED);
        assertThat(failed.getErrorKey()).isEqualTo(ErrorKey.NOTEBOOK_SOURCE_INTERRUPTED.name());
    }

    // ---------------------------------------------------------------- helpers

    private SourceDTO ready(byte[] pdf) {
        SourceDTO added = sourceService.addPdf(user, topicId, upload("book.pdf", pdf));
        ingestionService.complete(added.id(), user.getId());
        return added;
    }

    private UUID topic(User owner, String title) {
        return pageService.createTopic(owner, new CreateTopicRequestDTO(title, null, null, null, null, null)).id();
    }

    private static CreateHighlightRequestDTO highlight(int page, HighlightColor color, String note) {
        return new CreateHighlightRequestDTO(page, List.of(new RectDTO(0.1, 0.2, 0.5, 0.03)),
                "halves the window", "congestion control ", " when a segment", color, note);
    }
}
