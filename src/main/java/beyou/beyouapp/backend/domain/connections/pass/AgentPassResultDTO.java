package beyou.beyouapp.backend.domain.connections.pass;

/** What a pass asked for by hand answered, with the home state as it stands after it. */
public record AgentPassResultDTO(AgentPassService.Outcome outcome, AgentHomeDTO home) {}
