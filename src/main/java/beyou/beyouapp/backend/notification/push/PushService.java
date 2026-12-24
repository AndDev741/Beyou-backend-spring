package beyou.beyouapp.backend.notification.push;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import beyou.beyouapp.backend.domain.connections.approval.AgentApprovalRepository;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalStatus;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import lombok.extern.slf4j.Slf4j;

/**
 * Phone notifications for the assistant: the note its own check wrote, and proposals that
 * wait for a yes.
 *
 * <p>Two things reach a phone and nothing else does. {@link #noteWritten} is called by the
 * assistant's own check after it wrote a note. {@link #remind} is called by
 * {@link PushReminderScheduler} and tells an account that proposals have been waiting, once
 * per proposal, with a pause between two notifications.
 *
 * <p>No method here throws into its caller for a reason of delivery. A note is written and a
 * proposal is queued whether or not a phone could be told.
 *
 * <p>No transaction is held across a call to Firebase: every repository call is its own.
 */
@Service
@Slf4j
public class PushService {

    /** The Android channel both kinds of notification are shown on. The app creates it. */
    public static final String CHANNEL = "assistant";

    /** What the app reads from a tapped notification to decide where to open. */
    public static final String KIND = "kind";
    public static final String KIND_NOTE = "ASSISTANT_NOTE";
    public static final String KIND_WAITING = "APPROVALS_WAITING";

    /** Accounts one reminder run looks at. Above it the rest wait for the next run. */
    static final int ACCOUNTS_PER_RUN = 500;

    private final PushDeviceRepository devices;
    private final AgentApprovalRepository approvals;
    private final UserRepository users;
    private final PushSender sender;
    private final Duration remindAfter;
    private final Duration coolDown;

    private Clock clock = Clock.systemUTC();

    public PushService(PushDeviceRepository devices, AgentApprovalRepository approvals, UserRepository users,
            PushSender sender,
            @Value("${push.reminder.after-minutes:15}") long afterMinutes,
            @Value("${push.reminder.cool-down-minutes:180}") long coolDownMinutes) {
        this.devices = devices;
        this.approvals = approvals;
        this.users = users;
        this.sender = sender;
        this.remindAfter = Duration.ofMinutes(Math.max(0, afterMinutes));
        this.coolDown = Duration.ofMinutes(Math.max(0, coolDownMinutes));
    }

    /** Whether this server can send at all. A phone asks before it asks the person. */
    public boolean available() {
        return sender.available();
    }

    /**
     * Stores a phone's token for this account, or says it is still in use. The same token under
     * another account moves here.
     *
     * @throws BusinessException {@code INVALID_REQUEST} for a token that cannot be one
     */
    public void register(User user, String token, PushPlatform platform) {
        String clean = clean(token);
        if (platform == null) {
            throw new BusinessException(ErrorKey.INVALID_REQUEST, "Say which platform the phone runs");
        }
        Instant now = clock.instant();
        devices.upsert(UUID.randomUUID(), user.getId(), clean, platform.name(), now);
        List<PushDevice> held = devices.findByUserIdOrderByLastSeenAtDesc(user.getId());
        for (int i = PushDevice.MAX_PER_ACCOUNT; i < held.size(); i++) {
            devices.remove(held.get(i).getId());
        }
    }

    /** A phone turning its notifications off, or signing out. Unknown tokens are not an error. */
    public void forget(User user, String token) {
        devices.forget(user.getId(), clean(token));
    }

    /**
     * The assistant's own check wrote a note. Tells the account's phones, and counts the
     * proposals that came with it as told.
     *
     * @param approvalIds the proposals the note brought, possibly none
     */
    public void noteWritten(User user, UUID chatId, Collection<UUID> approvalIds) {
        try {
            if (!sender.available()) {
                return;
            }
            int proposals = approvalIds == null ? 0 : approvalIds.size();
            Map<String, String> data = new LinkedHashMap<>();
            data.put(KIND, KIND_NOTE);
            if (chatId != null) {
                data.put("chatId", chatId.toString());
            }
            int reached = send(user.getId(), PushText.note(user.getLanguageInUse(), proposals), data);
            if (reached > 0 && proposals > 0) {
                approvals.markPushedByIds(user.getId(), approvalIds, clock.instant());
            }
        } catch (RuntimeException e) {
            log.warn("The note of user {} reached no phone: {}", user.getId(), e.getClass().getSimpleName());
        }
    }

    /**
     * Tells every account whose proposals have waited long enough, once per proposal.
     *
     * @return how many accounts were sent a notification
     */
    public int remind() {
        if (!sender.available()) {
            return 0;
        }
        int told = 0;
        List<UUID> accounts = devices.findAccounts();
        if (accounts.size() > ACCOUNTS_PER_RUN) {
            log.warn("{} accounts have a phone registered and one reminder run looks at {}", accounts.size(),
                    ACCOUNTS_PER_RUN);
            accounts = accounts.subList(0, ACCOUNTS_PER_RUN);
        }
        for (UUID userId : accounts) {
            try {
                if (remind(userId)) {
                    told++;
                }
            } catch (RuntimeException e) {
                log.warn("The reminder for user {} failed: {}", userId, e.getClass().getSimpleName());
            }
        }
        return told;
    }

    private boolean remind(UUID userId) {
        Instant now = clock.instant();
        Instant last = approvals.lastPush(userId);
        if (last != null && last.plus(coolDown).isAfter(now)) {
            return false;
        }
        // The update is the claim, taken before anything is sent: a second replica running
        // the same minute finds nothing left to mark and stays quiet.
        int claimed = approvals.markPushed(userId, ApprovalStatus.PENDING, now.minus(remindAfter), now);
        if (claimed == 0) {
            return false;
        }
        long waiting = approvals.countWaiting(userId, ApprovalStatus.PENDING, now);
        int count = (int) Math.min(Math.max(waiting, claimed), 99);
        String language = users.findById(userId).map(User::getLanguageInUse).orElse(null);
        return send(userId, PushText.waiting(language, count), Map.of(KIND, KIND_WAITING)) > 0;
    }

    /** @return how many phones Firebase took the message for */
    private int send(UUID userId, String body, Map<String, String> data) {
        int reached = 0;
        for (PushDevice device : devices.findByUserIdOrderByLastSeenAtDesc(userId)) {
            PushSender.Result result = sender.send(
                    new PushSender.Message(device.getToken(), PushText.TITLE, body, data, CHANNEL));
            if (result == PushSender.Result.SENT) {
                reached++;
            } else if (result == PushSender.Result.GONE) {
                devices.remove(device.getId());
            }
        }
        return reached;
    }

    /** For the data export: which phones, since when. Never the token. */
    public List<Map<String, Object>> exportForUser(UUID userId) {
        return devices.findByUserIdOrderByLastSeenAtDesc(userId).stream().map(device -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("platform", device.getPlatform());
            map.put("registeredAt", device.getCreatedAt());
            map.put("lastSeenAt", device.getLastSeenAt());
            return map;
        }).toList();
    }

    private static String clean(String token) {
        String value = token == null ? "" : token.strip();
        if (value.isEmpty() || value.length() > PushDevice.TOKEN_MAX
                || value.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new BusinessException(ErrorKey.INVALID_REQUEST, "That is not a push token");
        }
        return value;
    }

    /** For the tests, which move time. */
    void setClock(Clock clock) {
        this.clock = clock;
    }
}
