package beyou.beyouapp.backend.domain.connections.dto;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import jakarta.validation.constraints.NotNull;

/** How far the assistant should be allowed to go in beFree once it is connected: READ or ACT. */
public record BefreeStartRequest(@NotNull ConnectionLevel level) {}
