package beyou.beyouapp.backend.domain.notebook.dto;

import java.util.UUID;

import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A passage of a book to quote at the end of a page ("To notes" in the reader). Colour defaults to YELLOW. */
public record BookQuoteDTO(
        @NotNull UUID sourceId,
        @NotNull @Min(1) Integer pageNumber,
        @NotBlank @Size(max = 4000) String text,
        HighlightColor color) {
}
