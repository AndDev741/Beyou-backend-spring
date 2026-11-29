package beyou.beyouapp.backend.domain.notebook.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.notebook.NotebookPage;
import beyou.beyouapp.backend.domain.notebook.ai.dto.CitationDTO;
import beyou.beyouapp.backend.domain.notebook.ai.dto.PassageRequestDTO;
import beyou.beyouapp.backend.domain.notebook.source.NotebookRetriever;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSource;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceService;
import beyou.beyouapp.backend.domain.notebook.source.SourceChunkStore;
import beyou.beyouapp.backend.domain.notebook.source.TextChunker;
import beyou.beyouapp.backend.domain.notebook.study.StudyScopes;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;

/**
 * The numbered passages an answer is allowed to stand on, and the citations that come back.
 *
 * <p>Two kinds of passage. The person's own notes come from the pages the page's study scope
 * covers ({@link StudyScopes}: the page and its ancestors by default, or everything under it, or
 * the whole topic), always fresh because they are read from the pages' current text, and the
 * sources come from
 * {@link NotebookRetriever} over the sources this page may read. Notes go first: they are what
 * the person wrote, and an answer that agrees with them is the one that sticks.
 *
 * <p>A question asked about a passage selected in the book reader pins that book's chunks around
 * the selection first, at most {@link #PINNED_PASSAGES} of them (its own page before the
 * {@link #PINNED_PAGES} pages either side, the ones sharing the most words with the selection ahead
 * on each), so the answer's citations land on the book and the page the person is reading. The
 * usual retrieval for the question then adds its own {@link #SOURCE_PASSAGES}, minus any already
 * pinned: a question about a passage often names something from elsewhere in the book, and the
 * pinned pages must not crowd that out. A question without a passage is unchanged.
 *
 * <p>Numbers are assigned here and nowhere else, and {@link #citations} drops any number the model
 * wrote that is not in the list. A citation the reader cannot open is worse than none.
 */
@Component
@RequiredArgsConstructor
public class StudyContextBuilder {

    static final int SOURCE_PASSAGES = 6;
    static final int PAGE_PASSAGES = 3;
    static final int MAX_PASSAGE_CHARS = 1500;
    /** Pages either side of a selected passage whose chunks are pinned ahead of retrieval. */
    static final int PINNED_PAGES = 1;
    /** Chunks pinned around a selected passage, on top of the {@link #SOURCE_PASSAGES} retrieved. */
    static final int PINNED_PASSAGES = 4;
    private static final Pattern MARKER = Pattern.compile("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]");

    private final NotebookSourceService sourceService;
    private final NotebookRetriever retriever;
    private final StudyScopes scopes;
    private final SourceChunkStore chunkStore;

    /**
     * @param goal what the person set out to get from studying the page (the study room's setup),
     *             or null. Not a passage: it steers the answer and is never cited.
     */
    public record Context(List<Passage> passages, String goal) {

        public Context(List<Passage> passages) {
            this(passages, null);
        }

        public boolean isEmpty() {
            return passages.isEmpty();
        }

        /** The passages as the model reads them. */
        public String render() {
            StringBuilder sb = new StringBuilder();
            if (goal != null && !goal.isBlank()) {
                sb.append("The person's goal for studying this: ").append(goal.strip())
                        .append("\nAim the answer at that goal.\n\n");
            }
            sb.append("Passages:\n");
            for (Passage p : passages) {
                sb.append('[').append(p.number()).append("] ").append(p.label()).append('\n')
                        .append(p.text()).append("\n\n");
            }
            return sb.toString();
        }
    }

    /** Passages for a question asked on {@code page}. */
    public Context forQuestion(User user, NotebookPage page, String question) {
        return build(user, page, question, false, null);
    }

    /**
     * Passages for a question about a passage of a book. The caller has already checked that the
     * book is the person's and in this page's scope; {@code passage} may be null.
     */
    public Context forQuestion(User user, NotebookPage page, String question, PassageRequestDTO passage) {
        return build(user, page, question, false, passage);
    }

    /** Passages for a task about the page as a whole (a summary, a quiz): no question to rank by. */
    public Context forPage(User user, NotebookPage page) {
        String text = page.getContentText() == null ? "" : page.getContentText();
        String query = page.getTitle() + " " + text.substring(0, Math.min(500, text.length()));
        return build(user, page, query, true, null);
    }

    private Context build(User user, NotebookPage page, String query, boolean wholePage, PassageRequestDTO passage) {
        List<Passage> passages = new ArrayList<>();
        Set<String> tokens = tokens(query);

        // The person's notes, from the pages the study scope covers, best matches only.
        List<ScoredText> notes = new ArrayList<>();
        for (NotebookPage scoped : scopes.pagesFor(page, page.getStudyScope())) {
            String text = scoped.getContentText();
            if (text == null || text.isBlank()) continue;
            boolean self = scoped.getId().equals(page.getId());
            for (TextChunker.Chunk chunk : TextChunker.chunk(List.of(new TextChunker.PageText(null, text)))) {
                int score = overlap(tokens, chunk.content()) + (self ? 2 : 0);
                // A whole-page task reads the page in order; a question reads what matches.
                if (wholePage && self) score = 1000 - chunk.ordinal();
                notes.add(new ScoredText(scoped, chunk.content(), score));
            }
        }
        notes.sort(Comparator.comparingInt(ScoredText::score).reversed());
        int notesWanted = wholePage ? PAGE_PASSAGES + 1 : PAGE_PASSAGES;
        for (ScoredText note : notes.stream().filter(n -> n.score() > 0).limit(notesWanted).toList()) {
            passages.add(new Passage(passages.size() + 1, Passage.PAGE, null, null, note.page().getId(),
                    "Your page \"" + note.page().getTitle() + "\"", null, cap(note.text())));
        }

        List<NotebookSource> sources = sourceService.readable(user, page.getId());
        Map<UUID, NotebookSource> byId = new HashMap<>(sourceService.byId(sources));
        List<SourceChunkStore.StoredChunk> chosen = new ArrayList<>();
        if (passage != null) {
            chosen.addAll(pinned(passage));
            // The selected book may be switched off or still being completed, and the person
            // asked about it anyway: its title is needed to label the pinned chunks.
            if (!chosen.isEmpty() && !byId.containsKey(passage.sourceId())) {
                sourceService.byIdForUser(user, passage.sourceId()).ifPresent(s -> byId.put(s.getId(), s));
            }
        }
        // The retrieval keeps its full cap whatever was pinned, deduplicated against the pinned
        // chunks: at most PINNED_PASSAGES + SOURCE_PASSAGES source passages for a passage question.
        Set<UUID> seen = chosen.stream().map(SourceChunkStore.StoredChunk::id).collect(Collectors.toSet());
        for (SourceChunkStore.StoredChunk chunk :
                retriever.retrieve(NotebookSourceService.ids(sources), query, SOURCE_PASSAGES)) {
            if (seen.add(chunk.id())) chosen.add(chunk);
        }
        for (SourceChunkStore.StoredChunk chunk : chosen) {
            NotebookSource source = byId.get(chunk.sourceId());
            if (source == null) continue;
            String label = source.getTitle() + " (" + source.getKind().name().toLowerCase(Locale.ROOT)
                    + (chunk.pageNumber() != null ? ", page " + chunk.pageNumber() : "") + ")";
            passages.add(new Passage(passages.size() + 1, Passage.SOURCE, source.getId(), chunk.id(), null,
                    label, chunk.pageNumber(), cap(chunk.content())));
        }
        return new Context(passages, page.getStudyGoal());
    }

    /**
     * The chunks of the selected book on the selection's page and {@link #PINNED_PAGES} either side,
     * at most {@link #PINNED_PASSAGES}: the selection's own page first, then its neighbours, and on
     * each the chunks sharing the most words with the selection ahead, then reading order.
     */
    List<SourceChunkStore.StoredChunk> pinned(PassageRequestDTO passage) {
        int page = passage.pageNumber();
        Set<String> quoted = tokens(passage.text());
        return chunkStore.byPages(passage.sourceId(), Math.max(1, page - PINNED_PAGES), page + PINNED_PAGES).stream()
                .sorted(Comparator
                        .comparingInt((SourceChunkStore.StoredChunk c) ->
                                Math.abs((c.pageNumber() == null ? page : c.pageNumber()) - page))
                        .thenComparingInt(c -> -overlap(quoted, c.content()))
                        .thenComparingInt(SourceChunkStore.StoredChunk::ordinal))
                .limit(PINNED_PASSAGES)
                .toList();
    }

    /**
     * The citations an answer earned: every [n] in its text plus any the model listed, kept only
     * when n is a passage that was actually given, in the order they first appear.
     */
    public List<CitationDTO> citations(Context context, String markdown, List<Integer> listed) {
        Map<Integer, Passage> byNumber = new HashMap<>();
        context.passages().forEach(p -> byNumber.put(p.number(), p));
        Set<Integer> numbers = new LinkedHashSet<>();
        if (markdown != null) {
            Matcher m = MARKER.matcher(markdown);
            while (m.find()) {
                for (String n : m.group(1).split("\\s*,\\s*")) {
                    numbers.add(Integer.parseInt(n));
                }
            }
        }
        if (listed != null) numbers.addAll(listed);
        return numbers.stream()
                .filter(byNumber::containsKey)
                .map(byNumber::get)
                .map(p -> new CitationDTO(p.number(), p.kind(), p.sourceId(), p.chunkId(), p.pageId(),
                        p.label(), p.pageNumber(), excerpt(p.text())))
                .toList();
    }

    /** [n] markers that point at nothing are removed, so the reader never sees a dead one. */
    public String withoutDeadMarkers(Context context, String markdown) {
        if (markdown == null) return "";
        Set<Integer> valid = context.passages().stream().map(Passage::number).collect(Collectors.toSet());
        Matcher m = MARKER.matcher(markdown);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            List<String> kept = Arrays.stream(m.group(1).split("\\s*,\\s*"))
                    .filter(n -> valid.contains(Integer.parseInt(n)))
                    .toList();
            m.appendReplacement(out, kept.isEmpty() ? "" : Matcher.quoteReplacement("[" + String.join(", ", kept) + "]"));
        }
        m.appendTail(out);
        return out.toString().replaceAll(" +([.,;:])", "$1").strip();
    }

    static Set<String> tokens(String text) {
        if (text == null) return Set.of();
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
                .filter(t -> t.length() >= 3)
                .collect(Collectors.toSet());
    }

    private static int overlap(Set<String> tokens, String text) {
        if (tokens.isEmpty()) return 0;
        Set<String> words = tokens(text);
        int score = 0;
        for (String token : tokens) {
            if (words.contains(token)) score++;
        }
        return score;
    }

    private static String cap(String text) {
        return text.length() <= MAX_PASSAGE_CHARS ? text : text.substring(0, MAX_PASSAGE_CHARS) + "…";
    }

    private static String excerpt(String text) {
        return text.length() <= 280 ? text : text.substring(0, 280).strip() + "…";
    }

    private record ScoredText(NotebookPage page, String text, int score) {
    }
}
