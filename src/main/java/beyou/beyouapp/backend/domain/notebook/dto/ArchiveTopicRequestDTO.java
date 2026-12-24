package beyou.beyouapp.backend.domain.notebook.dto;

import jakarta.validation.constraints.NotNull;

/** The state to be in, not a toggle: sending the same value twice changes nothing. */
public record ArchiveTopicRequestDTO(@NotNull Boolean archived) {
}
