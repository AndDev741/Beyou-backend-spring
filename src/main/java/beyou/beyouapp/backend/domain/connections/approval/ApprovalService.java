package beyou.beyouapp.backend.domain.connections.approval;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import beyou.beyouapp.backend.domain.calendar.CalendarService;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarTaskRequestDTO;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.GoogleSource;
import beyou.beyouapp.backend.domain.connections.befree.BefreeApi;
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi;
import beyou.beyouapp.backend.domain.connections.notion.NotionConnectionService;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * The approval queue: what the assistant wants to do outside Beyou, and the person's answer.
 *
 * <p>A proposal is written by a tool call or by the assistant's own pass and never blocks
 * either: the queue methods store a row and return. The action runs here, in
 * {@link #approve}, and only here. That is the one place where Beyou writes to somebody's
 * Google Calendar, sends mail in their name or changes their beFree ledger, and it is reached
 * by a signed-in request and by nothing a model can call.
 *
 * <p><b>Once.</b> Approve first claims the row (a conditional update), then acts, then closes
 * it. Two taps, two devices or a retried request claim once. When the server stops between the
 * claim and the close, nobody knows whether the action ran, so the row closes as failed on the
 * next read instead of running again: a second copy of an email is worse than a missing one.
 *
 * <p><b>Nothing done, nothing closed.</b> When the action could not even start (the account
 * was disconnected, the level was lowered, the API is switched off at Google, beFree's server
 * could not be reached) the claim is given back and the proposal stays pending with the reason
 * on it, so fixing the cause and tapping again is enough.
 *
 * <p>No transaction spans a call to Google, beFree or Notion. Every repository call is its own.
 */
@Service
@Slf4j
public class ApprovalService {

    /** A mail nobody answered about in a week is no longer the reply that was proposed. */
    static final Duration MAIL_TTL = Duration.ofDays(7);
    /** A change to the ledger nobody answered about in a week was proposed for a week that is over. */
    static final Duration BEFREE_TTL = Duration.ofDays(7);
    /** A page or an edit nobody answered about in a week is no longer what the conversation was about. */
    static final Duration NOTION_TTL = Duration.ofDays(7);
    /** How far back the "recent" list looks. */
    static final Duration RECENT = Duration.ofDays(7);
    static final int RECENT_MAX = 20;
    /** Closed proposals older than this are deleted on a read. */
    static final Duration KEEP_CLOSED = Duration.ofDays(30);
    /** A claim this old without a close means the server stopped in the middle. */
    static final Duration STUCK_AFTER = Duration.ofMinutes(5);

    static final int DESCRIPTION_MAX = 2000;
    static final int LOCATION_MAX = 255;
    static final int MAIL_BODY_MAX = 5000;
    static final int MAIL_RECIPIENTS_MAX = 5;
    static final int NOTE_MAX = 1000;
    /** The arguments of a proposed beFree call, as JSON. A transaction is a few dozen characters. */
    static final int BEFREE_ARGUMENTS_MAX = 4000;
    /** The arguments of a proposed Notion call, as JSON. A page with a few screens of text fits. */
    static final int NOTION_ARGUMENTS_MAX = 8000;
    static final int LINK_MAX = 500;

    /** Errors after which nothing was done outside Beyou, so the proposal can wait and be tried again. */
    private static final Set<ErrorKey> NOTHING_DONE = Set.of(
            ErrorKey.CONNECTION_NOT_CONNECTED, ErrorKey.CONNECTION_CONSENT_NEEDED, ErrorKey.GOOGLE_API_DISABLED,
            ErrorKey.BEFREE_UNREACHABLE, ErrorKey.NOTION_UNREACHABLE);

    private static final Pattern ADDRESS = Pattern.compile("^[^\\s@<>,;\"]{1,64}@[^\\s@<>,;\"]{1,255}\\.[^\\s@<>,;\"]{2,63}$");
    private static final Pattern MESSAGE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    /** A page's address as Notion writes it in a tool's answer. Nothing else in an answer becomes a link. */
    private static final Pattern NOTION_PAGE = Pattern.compile(
            "https://(?:www\\.)?notion\\.(?:so|com)/[A-Za-z0-9_\\-/%.~]{1,400}(?:\\?[A-Za-z0-9_\\-=&%.~]{1,90})?");
    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");
    private static final TypeReference<LinkedHashMap<String, Object>> DETAIL = new TypeReference<>() {};

    private final AgentApprovalRepository approvals;
    private final GoogleConnectionService connections;
    private final GoogleApi google;
    private final BefreeConnectionService befree;
    private final NotionConnectionService notion;
    private final CalendarService calendarService;
    private final ObjectMapper mapper;
    private Clock clock = Clock.systemUTC();

    public ApprovalService(AgentApprovalRepository approvals, GoogleConnectionService connections,
            GoogleApi google, BefreeConnectionService befree, NotionConnectionService notion,
            CalendarService calendarService, ObjectMapper mapper) {
        this.approvals = approvals;
        this.connections = connections;
        this.google = google;
        this.befree = befree;
        this.notion = notion;
        this.calendarService = calendarService;
        this.mapper = mapper;
    }

    /** What queueing answered: the proposal, and whether the same one was already waiting. */
    public record Queued(ApprovalDTO approval, boolean alreadyWaiting) {}

    // ---- queueing ----

    /**
     * A new event for the person's Google calendar.
     *
     * @param start null for an event that takes the whole day
     * @param end   null for an hour after {@code start}
     * @throws IllegalArgumentException when a field is missing or the event is in the past, with
     *                                  a message the model can act on
     * @throws BusinessException        {@code APPROVAL_LIMIT_REACHED}
     */
    public Queued queueEvent(User user, String title, LocalDate date, LocalTime start, LocalTime end,
            String description, String location, String reason, ApprovalOrigin origin, UUID chatId) {
        String cleanTitle = required(title, "title", AgentApproval.TITLE_MAX);
        if (date == null) {
            throw new IllegalArgumentException("Missing date: send the day as YYYY-MM-DD");
        }
        if (start == null && end != null) {
            throw new IllegalArgumentException("An end time needs a start time. Send both, or neither for a whole day");
        }
        ZoneId zone = UserDateResolver.zoneOf(user);
        Instant startsAt = start == null
                ? date.plusDays(1).atStartOfDay(zone).toInstant()
                : date.atTime(start).atZone(zone).toInstant();
        if (!startsAt.isAfter(clock.instant())) {
            throw new IllegalArgumentException("That moment has already passed for this person. Their today is "
                    + UserDateResolver.today(user) + ". Propose a time still ahead");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", cleanTitle);
        detail.put("date", date.toString());
        detail.put("start", start == null ? null : start.format(HOUR_MINUTE));
        detail.put("end", start == null ? null : (end == null ? start.plusHours(1) : end).format(HOUR_MINUTE));
        detail.put("description", optional(description, DESCRIPTION_MAX));
        detail.put("location", optional(location, LOCATION_MAX));
        return queue(user, ApprovalKind.GOOGLE_CALENDAR_EVENT, cleanTitle, detail, reason, origin, chatId, startsAt);
    }

    /**
     * One plain-text email from the person's own address.
     *
     * @param replyToMessageId the Gmail id of the message this answers, or null for a new one
     * @throws IllegalArgumentException when an address is not one, or the subject or body is missing
     * @throws BusinessException        {@code APPROVAL_LIMIT_REACHED}
     */
    public Queued queueMail(User user, List<String> to, String subject, String body, String replyToMessageId,
            String reason, ApprovalOrigin origin, UUID chatId) {
        Set<String> recipients = new LinkedHashSet<>();
        for (String raw : to == null ? List.<String>of() : to) {
            String address = raw == null ? "" : raw.strip();
            if (address.isEmpty()) {
                continue;
            }
            if (!ADDRESS.matcher(address).matches()) {
                throw new IllegalArgumentException("\"" + address + "\" is not an email address. Send bare "
                        + "addresses like name@example.com, with no display name");
            }
            recipients.add(address);
        }
        if (recipients.isEmpty()) {
            throw new IllegalArgumentException("Missing to: send at least one email address");
        }
        if (recipients.size() > MAIL_RECIPIENTS_MAX) {
            throw new IllegalArgumentException("At most " + MAIL_RECIPIENTS_MAX + " recipients per email");
        }
        String cleanSubject = required(subject, "subject", AgentApproval.TITLE_MAX).replaceAll("[\\r\\n]+", " ");
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("Missing body: send the text of the email");
        }
        if (body.strip().length() > MAIL_BODY_MAX) {
            throw new IllegalArgumentException("The body is longer than " + MAIL_BODY_MAX + " characters. Shorten it");
        }
        String replyTo = replyToMessageId == null || replyToMessageId.isBlank() ? null : replyToMessageId.strip();
        if (replyTo != null && !MESSAGE_ID.matcher(replyTo).matches()) {
            throw new IllegalArgumentException("replyToMessageId is not a Gmail message id. Use the id searchGmail "
                    + "returned, or leave it out for a new email");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("to", List.copyOf(recipients));
        detail.put("subject", cleanSubject);
        detail.put("body", body.strip());
        detail.put("replyToMessageId", replyTo);
        return queue(user, ApprovalKind.GMAIL_SEND, cleanSubject, detail, reason, origin, chatId,
                clock.instant().plus(MAIL_TTL));
    }

    /**
     * A task for Beyou's own calendar. In a conversation the assistant creates these directly;
     * the unattended pass proposes them, since nobody asked.
     */
    public Queued queueTask(User user, String title, LocalDate date, LocalTime time, String note,
            String reason, ApprovalOrigin origin, UUID chatId) {
        String cleanTitle = required(title, "title", AgentApproval.TITLE_MAX);
        if (cleanTitle.length() < 2) {
            throw new IllegalArgumentException("The title needs at least 2 characters");
        }
        LocalDate today = UserDateResolver.today(user);
        if (date == null || date.isBefore(today)) {
            throw new IllegalArgumentException("The day has to be today (" + today + ") or later, as YYYY-MM-DD");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", cleanTitle);
        detail.put("date", date.toString());
        detail.put("time", time == null ? null : time.format(HOUR_MINUTE));
        detail.put("note", optional(note, NOTE_MAX));
        return queue(user, ApprovalKind.CALENDAR_TASK, cleanTitle, detail, reason, origin, chatId,
                date.plusDays(1).atStartOfDay(UserDateResolver.zoneOf(user)).toInstant());
    }

    /**
     * One call to a tool of beFree that changes the ledger.
     *
     * @param summary what the change is in the person's words, shown as the card's title:
     *                "Record lunch: 12.50 EUR"
     * @throws IllegalArgumentException when beFree has no such tool, the tool only reads, or the
     *                                  summary is missing, with a message the model can act on
     * @throws BusinessException        {@code CONNECTION_NOT_CONNECTED}, {@code CONNECTION_CONSENT_NEEDED}
     *                                  below "read and act", {@code BEFREE_UNREACHABLE},
     *                                  {@code BEFREE_REQUEST_FAILED}, {@code APPROVAL_LIMIT_REACHED}
     */
    public Queued queueBefree(User user, String tool, Map<String, Object> arguments, String summary,
            String reason, ApprovalOrigin origin, UUID chatId) {
        // Asked of beFree itself: the tool exists and is one that changes the ledger. A read
        // has nothing to approve, and a name the model made up would fail a week later.
        BefreeApi.ToolInfo info = befree.changingTool(user, tool);
        String cleanSummary = required(summary, "summary", AgentApproval.TITLE_MAX);
        Map<String, Object> given = arguments == null ? Map.of() : arguments;
        if (mapper.writeValueAsString(given).length() > BEFREE_ARGUMENTS_MAX) {
            throw new IllegalArgumentException("The arguments are longer than " + BEFREE_ARGUMENTS_MAX
                    + " characters. Propose one change at a time");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("tool", info.name());
        detail.put("toolTitle", info.title() == null || info.title().isBlank() ? info.name() : info.title());
        detail.put("summary", cleanSummary);
        detail.put("arguments", new LinkedHashMap<>(given));
        return queue(user, ApprovalKind.BEFREE_ACTION, cleanSummary, detail, reason, origin, chatId,
                clock.instant().plus(BEFREE_TTL));
    }

    /**
     * One call to a tool of Notion that changes something in the person's workspace.
     *
     * @param summary what the change is in the person's words, shown as the card's title:
     *                "Create the page 'Reading list 2027'"
     * @throws IllegalArgumentException when Notion has no such tool, the tool only reads, or the
     *                                  summary is missing, with a message the model can act on
     * @throws BusinessException        {@code CONNECTION_NOT_CONNECTED}, {@code CONNECTION_CONSENT_NEEDED}
     *                                  below "read and act", {@code NOTION_UNREACHABLE},
     *                                  {@code NOTION_REQUEST_FAILED}, {@code APPROVAL_LIMIT_REACHED}
     */
    public Queued queueNotion(User user, String tool, Map<String, Object> arguments, String summary,
            String reason, ApprovalOrigin origin, UUID chatId) {
        // Asked of Notion itself: the tool exists and is one that changes something. A read has
        // nothing to approve, and a name the model made up would fail a week later.
        McpAppApi.ToolInfo info = notion.changingTool(user, tool);
        String cleanSummary = required(summary, "summary", AgentApproval.TITLE_MAX);
        Map<String, Object> given = arguments == null ? Map.of() : arguments;
        if (mapper.writeValueAsString(given).length() > NOTION_ARGUMENTS_MAX) {
            throw new IllegalArgumentException("The arguments are longer than " + NOTION_ARGUMENTS_MAX
                    + " characters. Propose a shorter page, or one change at a time");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("tool", info.name());
        detail.put("toolTitle", info.title() == null || info.title().isBlank() ? info.name() : info.title());
        detail.put("summary", cleanSummary);
        detail.put("arguments", new LinkedHashMap<>(given));
        return queue(user, ApprovalKind.NOTION_ACTION, cleanSummary, detail, reason, origin, chatId,
                clock.instant().plus(NOTION_TTL));
    }

    private Queued queue(User user, ApprovalKind kind, String title, Map<String, Object> detail, String reason,
            ApprovalOrigin origin, UUID chatId, Instant expiresAt) {
        String json = mapper.writeValueAsString(detail);
        Instant now = clock.instant();
        approvals.expire(user.getId(), now, ApprovalStatus.EXPIRED, ApprovalStatus.PENDING);
        List<AgentApproval> waiting = approvals.findByUserIdAndStatusOrderByCreatedAtAsc(user.getId(), ApprovalStatus.PENDING);
        // A model that repeats its own call would otherwise leave two cards for one event.
        for (AgentApproval existing : waiting) {
            if (existing.getKind() == kind && existing.getDetail().equals(json)) {
                return new Queued(toDto(existing), true);
            }
        }
        if (waiting.size() >= AgentApproval.MAX_PENDING) {
            throw new BusinessException(ErrorKey.APPROVAL_LIMIT_REACHED,
                    AgentApproval.MAX_PENDING + " proposals are already waiting for this person's answer");
        }
        AgentApproval approval = new AgentApproval();
        approval.setId(UUID.randomUUID());
        approval.setUserId(user.getId());
        approval.setKind(kind);
        approval.setStatus(ApprovalStatus.PENDING);
        approval.setTitle(title);
        approval.setDetail(json);
        approval.setReason(optional(reason, AgentApproval.REASON_MAX));
        approval.setOrigin(origin);
        approval.setChatId(chatId);
        approval.setCreatedAt(now);
        approval.setExpiresAt(expiresAt);
        log.info("Queued a {} proposal for user {} ({})", kind, user.getId(), origin);
        return new Queued(toDto(approvals.save(approval)), false);
    }

    // ---- reading ----

    public ApprovalsDTO list(UUID userId) {
        Instant now = clock.instant();
        approvals.expire(userId, now, ApprovalStatus.EXPIRED, ApprovalStatus.PENDING);
        // The beFree and Notion ones first, each with its own error; what is left was meant for Google.
        approvals.failStuckOfKind(userId, ApprovalKind.BEFREE_ACTION, now.minus(STUCK_AFTER),
                ErrorKey.BEFREE_REQUEST_FAILED.name(), ApprovalStatus.FAILED, ApprovalStatus.PENDING);
        approvals.failStuckOfKind(userId, ApprovalKind.NOTION_ACTION, now.minus(STUCK_AFTER),
                ErrorKey.NOTION_REQUEST_FAILED.name(), ApprovalStatus.FAILED, ApprovalStatus.PENDING);
        approvals.failStuck(userId, now.minus(STUCK_AFTER), ErrorKey.GOOGLE_REQUEST_FAILED.name(),
                ApprovalStatus.FAILED, ApprovalStatus.PENDING);
        approvals.deleteClosedBefore(userId, now.minus(KEEP_CLOSED), ApprovalStatus.PENDING);
        List<ApprovalDTO> pending = approvals
                .findByUserIdAndStatusOrderByCreatedAtAsc(userId, ApprovalStatus.PENDING)
                .stream().map(this::toDto).toList();
        List<ApprovalDTO> recent = approvals
                .findClosedSince(userId, ApprovalStatus.PENDING, now.minus(RECENT), Pageable.ofSize(RECENT_MAX))
                .stream().map(this::toDto).toList();
        return new ApprovalsDTO(pending, recent);
    }

    /** How many proposals wait for an answer, expired ones left out. */
    public long pendingCount(UUID userId) {
        approvals.expire(userId, clock.instant(), ApprovalStatus.EXPIRED, ApprovalStatus.PENDING);
        return approvals.countByUserIdAndStatus(userId, ApprovalStatus.PENDING);
    }

    // ---- the answer ----

    /**
     * Runs the proposal.
     *
     * @return the proposal as it stands afterwards: DONE, FAILED, or still PENDING with an
     *         {@code errorKey} when nothing could be done yet
     * @throws BusinessException {@code APPROVAL_NOT_FOUND}, {@code APPROVAL_CLOSED},
     *                           {@code APPROVAL_EXPIRED}
     */
    public ApprovalDTO approve(User user, UUID id) {
        AgentApproval approval = approvals.findByIdAndUserId(id, user.getId())
                .orElseThrow(() -> new BusinessException(ErrorKey.APPROVAL_NOT_FOUND, "No such proposal"));
        Instant now = clock.instant();
        if (approval.getStatus() == ApprovalStatus.PENDING && approval.getDecidedAt() == null
                && approval.getExpiresAt().isBefore(now)) {
            approvals.expire(user.getId(), now, ApprovalStatus.EXPIRED, ApprovalStatus.PENDING);
            throw new BusinessException(ErrorKey.APPROVAL_EXPIRED, "This proposal's moment has passed");
        }
        if (approval.getStatus() == ApprovalStatus.EXPIRED) {
            // An earlier read of the queue already stored it as expired. Nobody answered it.
            throw new BusinessException(ErrorKey.APPROVAL_EXPIRED, "This proposal's moment has passed");
        }
        if (approval.getStatus() != ApprovalStatus.PENDING
                || approvals.claim(id, user.getId(), now, ApprovalStatus.PENDING) == 0) {
            throw new BusinessException(ErrorKey.APPROVAL_CLOSED, "This proposal was already answered");
        }
        try {
            String link = execute(user, approval);
            approvals.finish(id, ApprovalStatus.DONE, link, null, ApprovalStatus.PENDING);
            log.info("User {} approved a {} proposal and it went through", user.getId(), approval.getKind());
        } catch (BusinessException e) {
            if (NOTHING_DONE.contains(e.getErrorKey())) {
                approvals.release(id, e.getErrorKey().name(), ApprovalStatus.PENDING);
                log.warn("A {} proposal of user {} could not start: {}", approval.getKind(), user.getId(), e.getErrorKey());
            } else {
                approvals.finish(id, ApprovalStatus.FAILED, null, e.getErrorKey().name(), ApprovalStatus.PENDING);
                log.warn("A {} proposal of user {} failed: {}", approval.getKind(), user.getId(), e.getErrorKey());
            }
        } catch (RuntimeException e) {
            ErrorKey key = switch (approval.getKind()) {
                case BEFREE_ACTION -> ErrorKey.BEFREE_REQUEST_FAILED;
                case NOTION_ACTION -> ErrorKey.NOTION_REQUEST_FAILED;
                default -> ErrorKey.GOOGLE_REQUEST_FAILED;
            };
            approvals.finish(id, ApprovalStatus.FAILED, null, key.name(), ApprovalStatus.PENDING);
            log.error("A {} proposal of user {} failed unexpectedly", approval.getKind(), user.getId(), e);
        }
        return toDto(approvals.findByIdAndUserId(id, user.getId()).orElseThrow());
    }

    /** @throws BusinessException {@code APPROVAL_NOT_FOUND}, {@code APPROVAL_CLOSED}, {@code APPROVAL_EXPIRED} */
    public ApprovalDTO reject(UUID userId, UUID id) {
        AgentApproval approval = approvals.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(ErrorKey.APPROVAL_NOT_FOUND, "No such proposal"));
        if (approval.getStatus() == ApprovalStatus.EXPIRED) {
            throw new BusinessException(ErrorKey.APPROVAL_EXPIRED, "This proposal's moment has passed");
        }
        if (approvals.reject(id, userId, clock.instant(), ApprovalStatus.REJECTED, ApprovalStatus.PENDING) == 0) {
            throw new BusinessException(ErrorKey.APPROVAL_CLOSED, "This proposal was already answered");
        }
        return toDto(approvals.findByIdAndUserId(id, userId).orElseThrow());
    }

    /** @return where the result can be opened, or null */
    @SuppressWarnings("unchecked")
    private String execute(User user, AgentApproval approval) {
        Map<String, Object> detail = readDetail(approval.getDetail());
        return switch (approval.getKind()) {
            case GOOGLE_CALENDAR_EVENT -> {
                GoogleApi.NewEvent event = new GoogleApi.NewEvent(
                        (String) detail.get("title"),
                        LocalDate.parse((String) detail.get("date")),
                        time(detail.get("start")),
                        time(detail.get("end")),
                        (String) detail.get("description"),
                        (String) detail.get("location"));
                ZoneId zone = UserDateResolver.zoneOf(user);
                yield connections.withGoogle(user.getId(), GoogleSource.GOOGLE_CALENDAR, ConnectionLevel.ACT,
                        token -> google.insertEvent(token, event, zone)).link();
            }
            case GMAIL_SEND -> {
                sendMail(user, detail);
                yield null;
            }
            case CALENDAR_TASK -> {
                LocalDate date = LocalDate.parse((String) detail.get("date"));
                calendarService.create(user, new CalendarTaskRequestDTO((String) detail.get("title"),
                        (String) detail.get("note"), date, time(detail.get("time")), null));
                yield "/calendar?date=" + date;
            }
            case BEFREE_ACTION -> {
                Object arguments = detail.get("arguments");
                BefreeApi.ToolResult result = befree.act(user, (String) detail.get("tool"),
                        arguments instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of());
                if (result.error()) {
                    // The ledger itself said no: a category it does not have, an amount it will
                    // not take. What it said is not shown; it may quote the ledger.
                    throw new BusinessException(ErrorKey.BEFREE_REQUEST_FAILED, "beFree refused the change");
                }
                yield null;
            }
            case NOTION_ACTION -> {
                Object arguments = detail.get("arguments");
                McpAppApi.ToolResult result = notion.act(user, (String) detail.get("tool"),
                        arguments instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of());
                if (result.error()) {
                    // Notion itself said no: a page it cannot find, a property it does not
                    // have. What it said is not shown; it may quote the workspace.
                    throw new BusinessException(ErrorKey.NOTION_REQUEST_FAILED, "Notion refused the change");
                }
                yield notionPage(result.text());
            }
        };
    }

    @SuppressWarnings("unchecked")
    private void sendMail(User user, Map<String, Object> detail) {
        List<String> to = new ArrayList<>((List<String>) detail.get("to"));
        String subject = (String) detail.get("subject");
        String body = (String) detail.get("body");
        String replyTo = (String) detail.get("replyToMessageId");
        String threadId = null;
        String inReplyTo = null;
        if (replyTo != null) {
            try {
                GoogleApi.MailMessage original = connections.withGoogle(user.getId(), GoogleSource.GMAIL,
                        ConnectionLevel.READ, token -> google.readMail(token, replyTo));
                threadId = original.threadId();
                inReplyTo = original.messageIdHeader();
            } catch (BusinessException e) {
                if (e.getErrorKey() != ErrorKey.GOOGLE_ITEM_NOT_FOUND) {
                    throw e;
                }
                // The message answered is gone. The mail still goes, as a conversation of its own.
            }
        }
        GoogleApi.OutgoingMail mail = new GoogleApi.OutgoingMail(to, subject, body, threadId, inReplyTo);
        connections.withGoogle(user.getId(), GoogleSource.GMAIL, ConnectionLevel.ACT,
                token -> google.sendMail(token, mail));
    }

    // ---- shapes ----

    private ApprovalDTO toDto(AgentApproval approval) {
        return new ApprovalDTO(approval.getId(), approval.getKind(), approval.getStatus(), approval.getTitle(),
                readDetail(approval.getDetail()), approval.getReason(), approval.getOrigin(),
                approval.getCreatedAt(), approval.getExpiresAt(),
                // While a claim is open the row is still pending; the answer's time is not news yet.
                approval.getStatus() == ApprovalStatus.PENDING ? null : approval.getDecidedAt(),
                approval.getErrorKey(), approval.getLink());
    }

    private Map<String, Object> readDetail(String json) {
        try {
            return mapper.readValue(json, DETAIL);
        } catch (RuntimeException e) {
            log.error("An approval's detail could not be read", e);
            return new LinkedHashMap<>();
        }
    }

    /** For the data export: every proposal ever kept, with its answer. */
    public List<Map<String, Object>> exportForUser(UUID userId) {
        return approvals.findByUserIdOrderByCreatedAtAsc(userId).stream().map(approval -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", approval.getId());
            map.put("kind", approval.getKind());
            map.put("status", approval.getStatus());
            map.put("title", approval.getTitle());
            map.put("detail", readDetail(approval.getDetail()));
            map.put("reason", approval.getReason());
            map.put("origin", approval.getOrigin());
            map.put("createdAt", approval.getCreatedAt());
            map.put("decidedAt", approval.getDecidedAt());
            map.put("link", approval.getLink());
            return map;
        }).toList();
    }

    private static LocalTime time(Object value) {
        return value == null ? null : LocalTime.parse((String) value, HOUR_MINUTE);
    }

    private static String required(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + field);
        }
        String clean = value.strip();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private static String optional(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String clean = value.strip();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    /** Test seam. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** The first Notion page address in a tool's answer, so the card can open what was made. Null when there is none. */
    static String notionPage(String answer) {
        if (answer == null) {
            return null;
        }
        java.util.regex.Matcher found = NOTION_PAGE.matcher(answer);
        if (!found.find()) {
            return null;
        }
        // A full stop that ended the sentence the address stood in is not part of it.
        String address = found.group().replaceAll("[.~]+$", "");
        return address.length() <= LINK_MAX ? address : null;
    }
}
