package beyou.beyouapp.backend.domain.notebook.book.dto;

import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;
import jakarta.validation.constraints.Size;

/** A partial edit: null leaves a field alone, and {@code note: ""} clears the note. */
public record UpdateHighlightRequestDTO(HighlightColor color, @Size(max = 4000) String note) {
}
