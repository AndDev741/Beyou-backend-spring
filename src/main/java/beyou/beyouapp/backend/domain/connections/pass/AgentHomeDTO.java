package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Instant;
import java.util.UUID;

/**
 * What the assistant's first screen needs before anything else: how many proposals wait, and
 * where the assistant's own pass stands.
 */
public record AgentHomeDTO(long pendingApprovals, Proactive proactive) {

    /**
     * @param available     false while no outside app is readable or no model is configured;
     *                      the switch is disabled then
     * @param updatesChatId the conversation the pass writes into, once it wrote something
     * @param unread        the pass wrote since the person last looked
     */
    public record Proactive(boolean available, boolean enabled, Instant lastRunAt, UUID updatesChatId,
            boolean unread) {}
}
