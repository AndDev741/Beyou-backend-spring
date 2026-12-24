package beyou.beyouapp.backend.domain.notebook.book.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

/** One rectangle of a highlight, relative to the page box: every value in [0, 1]. */
public record RectDTO(
        @NotNull @DecimalMin("0") @DecimalMax("1") Double x,
        @NotNull @DecimalMin("0") @DecimalMax("1") Double y,
        @NotNull @DecimalMin("0") @DecimalMax("1") Double w,
        @NotNull @DecimalMin("0") @DecimalMax("1") Double h) {
}
