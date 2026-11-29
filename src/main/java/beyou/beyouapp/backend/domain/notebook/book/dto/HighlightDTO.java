package beyou.beyouapp.backend.domain.notebook.book.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;

/** A highlight as the reader draws and lists it. */
public record HighlightDTO(
        UUID id,
        UUID sourceId,
        int pageNumber,
        List<RectDTO> rects,
        String quote,
        String prefix,
        String suffix,
        HighlightColor color,
        String note,
        Instant createdAt,
        Instant updatedAt) {
}
