package beyou.beyouapp.backend.domain.connections.dto;

import beyou.beyouapp.backend.domain.connections.ConnectionClient;
import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import jakarta.validation.constraints.NotNull;

/** The levels wanted in each app, and which client is leaving for the consent screen. */
public record GoogleStartRequest(
        @NotNull ConnectionLevel calendar,
        @NotNull ConnectionLevel gmail,
        @NotNull ConnectionClient client) {}
