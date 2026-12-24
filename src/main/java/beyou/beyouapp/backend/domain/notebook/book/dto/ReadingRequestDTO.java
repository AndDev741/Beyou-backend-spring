package beyou.beyouapp.backend.domain.notebook.book.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** The page the person is on, 1-based physical. */
public record ReadingRequestDTO(@NotNull @Min(1) Integer page) {
}
