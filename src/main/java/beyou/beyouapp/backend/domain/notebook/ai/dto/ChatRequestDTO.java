package beyou.beyouapp.backend.domain.notebook.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * One study-room question. {@code passage} is set when it was asked about a selection in the
 * book reader (Ask, Explain, Simplify...): the client writes the message in the person's language
 * and the passage rides beside it.
 */
public record ChatRequestDTO(@NotBlank @Size(max = 2000) String message, @Valid PassageRequestDTO passage) {
}
