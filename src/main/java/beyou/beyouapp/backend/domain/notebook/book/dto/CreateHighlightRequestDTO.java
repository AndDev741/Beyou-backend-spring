package beyou.beyouapp.backend.domain.notebook.book.dto;

import java.util.List;

import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A new highlight. The page is physical and 1-based; a selection over two pages arrives cut to the
 * first by the reader.
 */
public record CreateHighlightRequestDTO(
        @NotNull @Min(1) Integer pageNumber,
        @NotEmpty @Size(max = 64) List<@NotNull @Valid RectDTO> rects,
        @NotBlank @Size(max = 4000) String quote,
        @Size(max = 200) String prefix,
        @Size(max = 200) String suffix,
        @NotNull HighlightColor color,
        @Size(max = 4000) String note) {
}
