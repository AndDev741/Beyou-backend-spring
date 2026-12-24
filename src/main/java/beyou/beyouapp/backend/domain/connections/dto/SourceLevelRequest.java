package beyou.beyouapp.backend.domain.connections.dto;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import jakarta.validation.constraints.NotNull;

public record SourceLevelRequest(@NotNull ConnectionLevel level) {}
