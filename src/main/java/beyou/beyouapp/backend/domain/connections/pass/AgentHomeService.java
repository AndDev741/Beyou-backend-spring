package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import beyou.beyouapp.backend.domain.aiAgent.llm.LlmProperties;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalService;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import lombok.RequiredArgsConstructor;

/**
 * What the assistant's first screen reads on arrival, and the switch for the assistant's own
 * pass. The pass is off until the person turns it on, and it can only be on while there is
 * something outside Beyou to read.
 */
@Service
@RequiredArgsConstructor
public class AgentHomeService {

    private final AgentProactiveRepository proactive;
    private final ApprovalService approvals;
    private final GoogleConnectionService connections;
    private final LlmProperties llm;
    private Clock clock = Clock.systemUTC();

    public AgentHomeDTO home(UUID userId) {
        AgentProactive state = proactive.findById(userId).orElse(null);
        boolean available = passAvailable(userId);
        return new AgentHomeDTO(approvals.pendingCount(userId), new AgentHomeDTO.Proactive(
                available,
                available && state != null && state.isEnabled(),
                state == null ? null : state.getLastRunAt(),
                state == null ? null : state.getUpdatesChatId(),
                state != null && state.isUnread()));
    }

    /** A model to ask, and at least one outside app the assistant may read. */
    public boolean passAvailable(UUID userId) {
        return llm.isConfigured() && connections.readsAnything(userId);
    }

    /** @throws BusinessException {@code CONNECTION_NOT_CONNECTED} when turning it on with nothing to read */
    public AgentHomeDTO setEnabled(UUID userId, boolean enabled) {
        if (enabled && !connections.readsAnything(userId)) {
            throw new BusinessException(ErrorKey.CONNECTION_NOT_CONNECTED,
                    "Connect Google Calendar or Gmail before turning this on");
        }
        AgentProactive state = stateOf(userId);
        state.setEnabled(enabled);
        state.setUpdatedAt(clock.instant());
        proactive.save(state);
        return home(userId);
    }

    public AgentHomeDTO seen(UUID userId) {
        AgentProactive state = proactive.findById(userId).orElse(null);
        if (state != null && state.isUnread()) {
            state.setUnread(false);
            state.setUpdatedAt(clock.instant());
            proactive.save(state);
        }
        return home(userId);
    }

    /** The account's row, made now when there is none. Not saved here. */
    AgentProactive stateOf(UUID userId) {
        return proactive.findById(userId).orElseGet(() -> {
            Instant now = clock.instant();
            AgentProactive fresh = new AgentProactive();
            fresh.setUserId(userId);
            fresh.setCreatedAt(now);
            fresh.setUpdatedAt(now);
            return fresh;
        });
    }

    /** For the data export. */
    public Map<String, Object> exportForUser(UUID userId) {
        AgentProactive state = proactive.findById(userId).orElse(null);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("enabled", state != null && state.isEnabled());
        map.put("lastRunAt", state == null ? null : state.getLastRunAt());
        map.put("mailLookedAtUntil", state == null ? null : state.getMailSeenUntil());
        return map;
    }
}
