package beyou.beyouapp.backend.domain.notebook.book;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.domain.notebook.NotebookOwnership;
import beyou.beyouapp.backend.domain.notebook.book.dto.CreateHighlightRequestDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.HighlightDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.RectDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.UpdateHighlightRequestDTO;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSource;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Highlights in a book. Every id goes through an owner check that cannot tell "someone else's"
 * from "does not exist": the source through {@link NotebookOwnership#source}, a highlight through
 * {@link NotebookBookHighlightRepository#findByIdAndUserId}.
 */
@Service
@RequiredArgsConstructor
public class BookHighlightService {

    /** Highlights one book can hold. A heavily marked 1000-page textbook is far under it. */
    public static final int MAX_PER_SOURCE = 3000;

    private static final TypeReference<List<RectDTO>> RECTS = new TypeReference<>() { };

    private final NotebookOwnership ownership;
    private final NotebookBookHighlightRepository repository;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<HighlightDTO> list(User user, UUID sourceId) {
        ownership.source(user.getId(), sourceId);
        return repository.findBySourceIdOrderByPageNumberAscCreatedAtAsc(sourceId).stream().map(this::toDto).toList();
    }

    @Transactional
    public HighlightDTO create(User user, UUID sourceId, CreateHighlightRequestDTO request) {
        NotebookSource source = ownership.source(user.getId(), sourceId);
        if (!source.hasFile()) {
            throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_FILE_MISSING, "Only a stored book takes highlights");
        }
        if (source.getPageCount() != null && request.pageNumber() > source.getPageCount()) {
            throw new BusinessException(ErrorKey.INVALID_REQUEST, "The book has " + source.getPageCount() + " pages");
        }
        if (repository.countBySourceId(sourceId) >= MAX_PER_SOURCE) {
            throw new BusinessException(ErrorKey.NOTEBOOK_HIGHLIGHT_LIMIT_REACHED,
                    "A book holds at most " + MAX_PER_SOURCE + " highlights");
        }
        Instant now = Instant.now();
        NotebookBookHighlight highlight = new NotebookBookHighlight();
        highlight.setUserId(user.getId());
        highlight.setSourceId(sourceId);
        highlight.setPageNumber(request.pageNumber());
        highlight.setRects(objectMapper.writeValueAsString(request.rects()));
        highlight.setQuote(request.quote().strip());
        highlight.setPrefix(blankToNull(request.prefix()));
        highlight.setSuffix(blankToNull(request.suffix()));
        highlight.setColor(request.color());
        highlight.setNote(blankToNull(request.note()));
        highlight.setCreatedAt(now);
        highlight.setUpdatedAt(now);
        return toDto(repository.save(highlight));
    }

    /** Colour and note only; null leaves a field as it is and an empty note clears it. */
    @Transactional
    public HighlightDTO update(User user, UUID highlightId, UpdateHighlightRequestDTO request) {
        NotebookBookHighlight highlight = owned(user, highlightId);
        if (request.color() != null) {
            highlight.setColor(request.color());
        }
        if (request.note() != null) {
            highlight.setNote(blankToNull(request.note()));
        }
        highlight.setUpdatedAt(Instant.now());
        return toDto(highlight);
    }

    @Transactional
    public void delete(User user, UUID highlightId) {
        repository.delete(owned(user, highlightId));
    }

    private NotebookBookHighlight owned(User user, UUID highlightId) {
        return repository.findByIdAndUserId(highlightId, user.getId())
                .orElseThrow(() -> new BusinessException(ErrorKey.NOTEBOOK_HIGHLIGHT_NOT_FOUND, "Highlight not found"));
    }

    public HighlightDTO toDto(NotebookBookHighlight h) {
        return new HighlightDTO(h.getId(), h.getSourceId(), h.getPageNumber(), rects(h.getRects()), h.getQuote(),
                h.getPrefix(), h.getSuffix(), h.getColor(), h.getNote(), h.getCreatedAt(), h.getUpdatedAt());
    }

    /** The stored rectangles, for the DTO and the export. */
    public List<RectDTO> rects(String json) {
        return json == null ? List.of() : objectMapper.readValue(json, RECTS);
    }

    private static String blankToNull(String text) {
        if (text == null) return null;
        String stripped = text.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
