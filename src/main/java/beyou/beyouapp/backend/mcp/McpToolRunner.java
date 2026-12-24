package beyou.beyouapp.backend.mcp;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import beyou.beyouapp.backend.domain.aiAgent.OutsideContentGuard;
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import beyou.beyouapp.backend.domain.connections.notion.NotionConnectionService;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.mcp.McpToolCatalog.App;
import beyou.beyouapp.backend.mcp.McpToolCatalog.Entry;
import beyou.beyouapp.backend.mcp.oauth.McpOAuthService.Access;
import beyou.beyouapp.backend.security.ratelimit.FeedbackQuota;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;

/**
 * Decides which tools a connected agent is offered and runs its calls through the assistant's own
 * callbacks, so an outside agent gets the same validation, ownership checks and approval queue as
 * the chat does.
 *
 * <p><b>After outside content.</b> In the chat, a turn that read mail, Google Calendar, beFree or
 * Notion may not edit or delete until the person's next message ({@link OutsideContentGuard}). This
 * server cannot see an outside agent's turns, so here the hold is on the connection and lasts
 * {@link #HOLD} from the last such read. It keeps the point of the rule, that text a stranger wrote
 * cannot be followed straight into a delete, and an agent that means it can wait.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class McpToolRunner {

    static final Duration HOLD = Duration.ofMinutes(5);

    private static final String HELD = "Held back: this connection read mail, Google Calendar, beFree or Notion in the "
            + "last five minutes, which hold text other people wrote. Until five minutes after that read, the tools that "
            + "edit, delete, complete or remember are refused, so nothing written there can make changes to the user's "
            + "Beyou. Nothing was changed. Tell the user what you intended to do, and do it later if they still want it.";

    record Result(String text, boolean error) {
    }

    private final McpToolCatalog catalog;
    private final BefreeConnectionService befree;
    private final NotionConnectionService notion;
    private final FeedbackQuota feedbackQuota;

    /** Connections that read outside content a moment ago, by grant id. */
    private final Cache<UUID, OutsideContentGuard> held =
            Caffeine.newBuilder().expireAfterWrite(HOLD).maximumSize(10_000).build();

    List<Entry> offered(User user, Access access) {
        boolean withBefree = access.outsideApps() && befree.usableBy(user);
        boolean withNotion = access.outsideApps() && notion.usableBy(user);
        return catalog.entries().stream()
                .filter(entry -> access.write() || entry.readOnly())
                .filter(entry -> switch (entry.app()) {
                    case BEYOU -> true;
                    case GOOGLE -> access.outsideApps();
                    case BEFREE -> withBefree;
                    case NOTION -> withNotion;
                })
                .toList();
    }

    /** Empty when this server has no such tool. A tool the connection may not use answers why. */
    Optional<Result> call(User user, Access access, String name, String arguments) {
        Entry entry = catalog.entries().stream().filter(tool -> tool.name().equals(name)).findFirst().orElse(null);
        if (entry == null) {
            return Optional.empty();
        }
        // Checked on every call and not only when listing: a client may call a tool it was never shown.
        if (!access.write() && !entry.readOnly()) {
            return refused("This connection may only read. The user can allow changes by disconnecting this app in "
                    + "Beyou, under Connected apps, and connecting it again with \"Read and change\".");
        }
        if (entry.app() != App.BEYOU && !access.outsideApps()) {
            return refused("The user did not let this connection reach the apps they connected to Beyou. They can by "
                    + "disconnecting this app in Beyou, under Connected apps, and connecting it again with them included.");
        }
        if ((entry.app() == App.BEFREE && !befree.usableBy(user)) || (entry.app() == App.NOTION && !notion.usableBy(user))) {
            return refused("The user has not connected this app to Beyou, or switched it off.");
        }
        OutsideContentGuard before = held.getIfPresent(access.grantId());
        if (before != null && before.refuses(name)) {
            log.warn("Tool {} held back for agent connection {}: it read outside content", name, access.grantId());
            return refused(HELD);
        }
        if (name.equals("submitUserFeedback") && !feedbackQuota.trySpend(user.getId())) {
            return refused("The feedback limit for this hour is used up. Try again later.");
        }

        OutsideContentGuard guard = new OutsideContentGuard();
        Map<String, Object> context = new HashMap<>();
        context.put("userId", user.getId());
        context.put(OutsideContentGuard.KEY, guard);
        try {
            return Optional.of(new Result(entry.callback().call(arguments, new ToolContext(context)), false));
        } catch (RuntimeException e) {
            return refused(explain(name, e));
        } finally {
            if (guard.outsideContentRead()) {
                held.put(access.grantId(), guard);
            }
        }
    }

    private static Optional<Result> refused(String why) {
        return Optional.of(new Result(why, true));
    }

    /**
     * What the agent is told about a failure. The tools' own refusals are written for a model and
     * go through as they are. Anything else may name tables and classes, so it stays in the log.
     */
    private static String explain(String name, RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BusinessException || cause instanceof IllegalArgumentException) {
                log.info("MCP tool {} refused a call: {}", name, cause.getMessage());
                return cause.getMessage();
            }
            if (cause instanceof JacksonException) {
                log.info("MCP tool {} was sent arguments it cannot read: {}", name, cause.getMessage());
                return "The arguments do not fit this tool's input schema: " + ((JacksonException) cause).getOriginalMessage();
            }
        }
        log.error("MCP tool {} failed", name, failure);
        return "Beyou could not complete this call. Read the current state before you try again.";
    }
}
