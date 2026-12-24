package beyou.beyouapp.backend.domain.notebook.ai.dto;

import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A passage selected in the book reader that a chat question is about. */
public record PassageRequestDTO(
        @NotNull UUID sourceId,
        @NotNull @Min(1) Integer pageNumber,
        @NotBlank @Size(max = 4000) String text) {
}
