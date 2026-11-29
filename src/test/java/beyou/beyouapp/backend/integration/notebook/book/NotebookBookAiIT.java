package beyou.beyouapp.backend.integration.notebook.book;

import static beyou.beyouapp.backend.integration.notebook.book.BookFixtures.book;
import static beyou.beyouapp.backend.integration.notebook.book.BookFixtures.newUser;
import static beyou.beyouapp.backend.integration.notebook.book.BookFixtures.upload;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import beyou.beyouapp.backend.domain.notebook.NotebookPageRepository;
import beyou.beyouapp.backend.domain.notebook.NotebookPageService;
import beyou.beyouapp.backend.domain.notebook.ai.NotebookLlm;
import beyou.beyouapp.backend.domain.notebook.ai.dto.LlmPayloads;
import beyou.beyouapp.backend.domain.notebook.ai.dto.PassageRequestDTO;
import beyou.beyouapp.backend.domain.notebook.board.NotebookBoardService;
import beyou.beyouapp.backend.domain.notebook.board.dto.CreateNodeRequestDTO;
import beyou.beyouapp.backend.domain.notebook.book.BookFileStore;
import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;
import beyou.beyouapp.backend.domain.notebook.book.NotebookBookService;
import beyou.beyouapp.backend.domain.notebook.dto.AppendRequestDTO;
import beyou.beyouapp.backend.domain.notebook.dto.BookQuoteDTO;
import beyou.beyouapp.backend.domain.notebook.dto.CreateTopicRequestDTO;
import beyou.beyouapp.backend.domain.notebook.source.EmbeddingClient;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSource;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceKind;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceRepository;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceService;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus;
import beyou.beyouapp.backend.domain.notebook.source.SourceChunkStore;
import beyou.beyouapp.backend.domain.notebook.source.SourceIngestionService;
import beyou.beyouapp.backend.domain.notebook.source.TextChunker;
import beyou.beyouapp.backend.domain.notebook.source.dto.SourceDTO;
import beyou.beyouapp.backend.domain.notebook.study.NotebookStudyService;
import beyou.beyouapp.backend.domain.notebook.study.dto.ChatMessageDTO;
import beyou.beyouapp.backend.domain.notebook.study.dto.ChatTurnDTO;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;

/**
 * The book reader where it meets what the notebook already had: completing an old source from its
 * file, a chat question about a selected passage, and a quote put in the notes. The model and the
 * embedding provider are mocks; everything around them is real.
 */
@AutoConfigureMockMvc
class NotebookBookAiIT extends AbstractIntegrationTest {

    // The same overrides as NotebookBookReaderIT, so the two share one application context.
    @MockitoBean private NotebookLlm llm;
    @MockitoBean private EmbeddingClient embeddingClient;

    @Autowired private NotebookPageService pageService;
    @Autowired private NotebookPageRepository pageRepository;
    @Autowired private NotebookBoardService boardService;
    @Autowired private NotebookSourceService sourceService;
    @Autowired private NotebookBookService bookService;
    @Autowired private NotebookStudyService studyService;
    @Autowired private SourceIngestionService ingestionService;
    @Autowired private NotebookSourceRepository sourceRepository;
    @Autowired private SourceChunkStore chunkStore;
    @Autowired private BookFileStore files;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbc;

    private User user;
    private UUID topicId;

    @BeforeEach
    void seed() {
        user = newUser(userRepository, "book-ai");
        topicId = pageService.createTopic(user, new CreateTopicRequestDTO("Networks", null, null, null, null, null)).id();
    }

    // --------------------------------------------------------------- complete

    /**
     * An old source whose reading stopped at page 3 of 6, with one of its three chunks embedded.
     * Attaching the file reads only pages 4 to 6, keeps the three chunks it had (ids, ordinals and
     * text), and embeds every chunk without a vector and only those.
     */
    @Test
    @SuppressWarnings("unchecked")
    void attachingTheFileCompletesTheBookAndKeepsTheChunksItHad() throws Exception {
        when(embeddingClient.enabled()).thenReturn(true);
        when(embeddingClient.batchSize()).thenReturn(2);
        when(embeddingClient.model()).thenReturn("test-embed");
        when(embeddingClient.embed(anyList())).thenAnswer(inv ->
                ((List<String>) inv.getArgument(0)).stream().map(t -> new float[] {1f, 0f}).toList());
        NotebookSource old = oldSource(6);
        List<UUID> oldIds = chunkStore.insert(old.getId(), user.getId(), TextChunker.chunk(List.of(
                new TextChunker.PageText(1, "Old page one."), new TextChunker.PageText(2, "Old page two."),
                new TextChunker.PageText(3, "Old page three."))));
        chunkStore.setEmbeddings(List.of(oldIds.get(0)), List.of(new float[] {0f, 1f}), "test-embed");

        SourceDTO attached = bookService.attach(user, old.getId(), upload("tcp.pdf", book(6)));
        assertThat(attached.hasFile()).isTrue();
        assertThat(attached.status()).isEqualTo(NotebookSourceStatus.PENDING);
        assertThat(files.exists(user.getId(), old.getId())).isTrue();

        ingestionService.complete(old.getId(), user.getId());

        List<SourceChunkStore.StoredChunk> chunks = chunkStore.forSource(old.getId());
        assertThat(chunks.subList(0, 3)).extracting(SourceChunkStore.StoredChunk::id).containsExactlyElementsOf(oldIds);
        assertThat(chunks.subList(0, 3)).extracting(SourceChunkStore.StoredChunk::content)
                .containsExactly("Old page one.", "Old page two.", "Old page three.");
        assertThat(chunks.subList(3, chunks.size())).extracting(SourceChunkStore.StoredChunk::pageNumber)
                .containsExactly(4, 5, 6);
        assertThat(chunks).extracting(SourceChunkStore.StoredChunk::ordinal).containsExactly(0, 1, 2, 3, 4, 5);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notebook_source_chunks WHERE source_id = ? "
                + "AND embedding IS NULL", Integer.class, old.getId())).isZero();
        ArgumentCaptor<List<String>> sent = ArgumentCaptor.forClass(List.class);
        verify(embeddingClient, atLeastOnce()).embed(sent.capture());
        List<String> embedded = sent.getAllValues().stream().flatMap(List::stream).toList();
        assertThat(embedded).hasSize(5).doesNotContain("Old page one.").contains("Old page two.", "Old page three.");

        NotebookSource done = sourceRepository.findById(old.getId()).orElseThrow();
        assertThat(done.getStatus()).isEqualTo(NotebookSourceStatus.READY);
        assertThat(done.getPageCount()).isEqualTo(6);

        // Run again (a retry, the boot sweep): nothing new to read, nothing to embed, same chunks.
        ingestionService.complete(old.getId(), user.getId());
        assertThat(chunkStore.forSource(old.getId())).extracting(SourceChunkStore.StoredChunk::id)
                .containsExactlyElementsOf(chunks.stream().map(SourceChunkStore.StoredChunk::id).toList());
    }

    @Test
    void aFileWithAnotherPageCountIsNotTheSameBook() throws Exception {
        NotebookSource old = oldSource(6);

        assertThatThrownBy(() -> bookService.attach(user, old.getId(), upload("other.pdf", book(4))))
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(ErrorKey.NOTEBOOK_BOOK_PAGES_MISMATCH);
        assertThat(files.exists(user.getId(), old.getId())).isFalse();
        assertThat(sourceRepository.findById(old.getId()).orElseThrow().hasFile()).isFalse();
    }

    @Test
    void onlyAPdfSourceTakesAFile() throws Exception {
        SourceDTO text = sourceService.addText(user, topicId,
                new beyou.beyouapp.backend.domain.notebook.source.dto.AddTextRequestDTO("Notes", "Plain notes."));

        assertThatThrownBy(() -> bookService.attach(user, text.id(), upload("tcp.pdf", book(1))))
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE);
    }

    // ------------------------------------------------------------ chat passage

    /**
     * The passage selected is on page 20; the question names the Nagle algorithm, which only page
     * 40 mentions. Pages 19 to 21 are long enough to make several chunks each, more than the old
     * shared cap of six. Page 20's chunk is pinned as [1], AND the retrieval for the question still
     * brings page 40: at most four pinned chunks sit on top of retrieval, they do not take its place.
     */
    @Test
    void aQuestionAboutAPassagePinsItsPagesAndStillRetrievesForTheQuestion() throws Exception {
        SourceDTO book = sourceService.addPdf(user, topicId, upload("book.pdf", BookFixtures.book(40, java.util.Map.of(
                19, BookFixtures.filler(40), 20, BookFixtures.filler(40), 21, BookFixtures.filler(40),
                40, List.of("The Nagle algorithm coalesces small segments into one.")))));
        ingestionService.complete(book.id(), user.getId());
        when(llm.call(eq(LlmPayloads.ChatPayload.class), anyString(), any()))
                .thenReturn(new LlmPayloads.ChatPayload("It resends early [1].", List.of(1), null));

        ChatTurnDTO turn = studyService.chat(user, topicId, "What about the Nagle algorithm here?",
                new PassageRequestDTO(book.id(), 20, "Fast retransmit resends after three duplicate acknowledgements."));

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llm).call(eq(LlmPayloads.ChatPayload.class), prompt.capture(), any());
        String sent = prompt.getValue();
        assertThat(sent)
                .contains("[1] book.pdf (pdf, page 20)")
                .contains("(pdf, page 40)").contains("Nagle algorithm coalesces")
                .contains("selected this passage from \"book.pdf\", page 20")
                .contains("Fast retransmit resends after three duplicate acknowledgements.");
        // At most 4 pinned plus 6 retrieved, each passage once.
        long sourcePassages = sent.lines().filter(l -> l.matches("\\[\\d+] book\\.pdf \\(pdf, page \\d+\\)")).count();
        assertThat(sourcePassages).isBetween(5L, 10L);
        assertThat(chunkStore.byPages(book.id(), 19, 21)).hasSizeGreaterThan(6);
        assertThat(turn.answer().citations()).singleElement()
                .satisfies(c -> assertThat(c.pageNumber()).isEqualTo(20));
        assertThat(turn.question().passage()).isNotNull();
        assertThat(turn.question().passage().sourceTitle()).isEqualTo("book.pdf");
        assertThat(turn.question().passage().pageNumber()).isEqualTo(20);
        assertThat(turn.answer().passage()).isNull();

        // The history reads it back on the question.
        List<ChatMessageDTO> history = studyService.study(user, topicId).messages();
        assertThat(history.get(0).passage().sourceId()).isEqualTo(book.id());
        assertThat(history.get(1).passage()).isNull();
    }

    @Test
    void aPassageFromABookOutsideThePagesScopeOrSomeoneElsesIsRefused() throws Exception {
        UUID trees = node(topicId, "Trees");
        UUID heaps = node(topicId, "Heaps");
        SourceDTO onTrees = ready(trees, 2);
        User stranger = newUser(userRepository, "book-ai-stranger");
        UUID strangerTopic = pageService.createTopic(stranger,
                new CreateTopicRequestDTO("Theirs", null, null, null, null, null)).id();
        SourceDTO theirs = sourceService.addPdf(stranger, strangerTopic, upload("theirs.pdf", book(2)));

        for (PassageRequestDTO passage : List.of(new PassageRequestDTO(onTrees.id(), 1, "halves the window"),
                new PassageRequestDTO(theirs.id(), 1, "halves the window"))) {
            assertThatThrownBy(() -> studyService.chat(user, heaps, "Explain this", passage))
                    .extracting(e -> ((BusinessException) e).getErrorKey())
                    .isEqualTo(ErrorKey.NOTEBOOK_SOURCE_NOT_FOUND);
        }
    }

    // --------------------------------------------------------------- bookQuote

    @Test
    void aQuoteGoesToTheEndOfThePageAsABookQuoteBlock() throws Exception {
        SourceDTO book = sourceService.addPdf(user, topicId, upload("tcp.pdf", book(12)));

        pageService.append(user, topicId, new AppendRequestDTO(null, null,
                new BookQuoteDTO(book.id(), 12, "Fast retransmit\nresends early.", HighlightColor.GREEN)));

        var page = pageRepository.findById(topicId).orElseThrow();
        assertThat(page.getContent()).contains("\"type\":\"bookQuote\"").contains("\"sourceId\":\"" + book.id() + "\"")
                .contains("\"pageNumber\":12").contains("\"color\":\"GREEN\"").contains("\"bookTitle\":\"tcp.pdf\"")
                .contains("\"text\":\"Fast retransmit resends early.\"");
        assertThat(page.getContentText()).contains("Fast retransmit resends early.").contains("tcp.pdf, p. 12");

        User stranger = newUser(userRepository, "book-quote-stranger");
        UUID strangerTopic = pageService.createTopic(stranger,
                new CreateTopicRequestDTO("Theirs", null, null, null, null, null)).id();
        assertThatThrownBy(() -> pageService.append(stranger, strangerTopic, new AppendRequestDTO(null, null,
                new BookQuoteDTO(book.id(), 1, "not yours", null))))
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(ErrorKey.NOTEBOOK_SOURCE_NOT_FOUND);
    }

    // ---------------------------------------------------------------- helpers

    /** A PDF source as the app wrote them before V48: read, never stored. */
    private NotebookSource oldSource(int pageCount) {
        Instant now = Instant.now();
        NotebookSource source = new NotebookSource();
        source.setUser(user);
        source.setPageId(topicId);
        source.setKind(NotebookSourceKind.PDF);
        source.setTitle("Systems Performance.pdf");
        source.setStatus(NotebookSourceStatus.READY);
        source.setProgress(100);
        source.setPageCount(pageCount);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        return sourceRepository.save(source);
    }

    private SourceDTO ready(UUID pageId, int pages) throws Exception {
        SourceDTO added = sourceService.addPdf(user, pageId, upload("book.pdf", book(pages)));
        ingestionService.complete(added.id(), user.getId());
        assertThat(Files.exists(files.path(user.getId(), added.id()))).isTrue();
        return added;
    }

    private UUID node(UUID boardPageId, String title) {
        return boardService.addNode(user, boardPageId,
                new CreateNodeRequestDTO(null, title, null, null, 0.0, 0.0, null, null, null)).node().pageId();
    }
}
