package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;

import beyou.beyouapp.backend.domain.aiAgent.chat.AgentMessageService;
import beyou.beyouapp.backend.domain.aiAgent.chat.ChatService;
import beyou.beyouapp.backend.domain.aiAgent.chat.dto.AgentSegment;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarTaskResponseDTO;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.connections.BeyouAgenda;
import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.GoogleSource;
import beyou.beyouapp.backend.domain.connections.OutsideData;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalService;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.notification.push.PushService;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserLanguage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The assistant working on its own: once a day, and whenever the person asks, it reads the mail
 * that arrived and the next three days of Google Calendar next to the Beyou routine, and
 * decides whether anything is worth saying.
 *
 * <p><b>Quiet is the usual outcome.</b> A scheduled pass with no new mail and no new or changed
 * event makes no model call at all. When there is something to read, the model may still answer
 * that none of it matters, and then nothing is written.
 *
 * <p><b>When it speaks</b> it leaves one message in the "updates" conversation and puts what
 * it proposes in the approval queue. Nothing is done: even a task on Beyou's own calendar is a
 * proposal here, since nobody asked for it.
 *
 * <p><b>What a hostile mail can reach.</b> The model call has no tools. What it returns is
 * checked here: at most {@link #MAX_PROPOSALS} proposals, a reply only to a mail that was in
 * the batch and only to the address that mail came from, never to an address the model wrote.
 * And every proposal still waits for the person.
 *
 * <p>Nothing about the mailbox is stored except the moment up to which mail was looked at.
 * No transaction is held anywhere in here: every step is a call to Google or to the model.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AgentPassService {

    public enum Outcome {
        /** A note was written into the updates conversation. */
        POSTED,
        /** Nothing worth saying. */
        QUIET,
        /** No model, nothing connected, or Google could not be read. */
        UNAVAILABLE
    }

    static final int MAX_PROPOSALS = 3;
    static final int MAX_MAIL = 15;
    static final int MAX_EVENTS = 40;
    /** Today and the two days after it. */
    static final int DAYS_AHEAD = 2;
    /** A first pass, or one after a long silence, never reads further back than this. */
    static final Duration MAIL_LOOKBACK_MAX = Duration.ofDays(3);
    static final Duration MAIL_LOOKBACK_FIRST = Duration.ofDays(1);
    static final int MESSAGE_MAX = 1200;

    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");
    private static final Pattern ADDRESS_IN_HEADER = Pattern.compile("<([^<>\\s]+@[^<>\\s]+)>\\s*$");
    private static final Pattern AUTOMATIC_SENDER =
            Pattern.compile("(?i)(no-?reply|do-?not-?reply|noreply|notifications?|mailer-daemon|newsletter)");

    private final AgentPassAi ai;
    private final AgentHomeService home;
    private final AgentProactiveRepository proactive;
    private final GoogleConnectionService connections;
    private final GoogleApi google;
    private final BeyouAgenda agenda;
    private final ApprovalService approvals;
    private final ChatService chatService;
    private final AgentMessageService messages;
    private final ChatMemory chatMemory;
    private final PushService push;
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();
    private Clock clock = Clock.systemUTC();

    /**
     * @param manual the person pressed "Run now". A manual pass reads even when nothing is new
     *               since the last one, and does not count as the day's scheduled pass
     */
    public Outcome run(User user, boolean manual) {
        UUID userId = user.getId();
        if (!home.passAvailable(userId)) {
            return Outcome.UNAVAILABLE;
        }
        if (!running.add(userId)) {
            // A second request while one is in flight: the first one's answer is the answer.
            return Outcome.QUIET;
        }
        try {
            return runOnce(user, manual);
        } finally {
            running.remove(userId);
        }
    }

    private Outcome runOnce(User user, boolean manual) {
        UUID userId = user.getId();
        Instant now = clock.instant();
        ZoneId zone = UserDateResolver.zoneOf(user);
        LocalDate today = UserDateResolver.today(user);
        AgentProactive state = home.stateOf(userId);
        Instant lastRun = state.getLastRunAt();

        ConnectionLevel gmailLevel = connections.level(userId, GoogleSource.GMAIL);
        ConnectionLevel calendarLevel = connections.level(userId, GoogleSource.GOOGLE_CALENDAR);

        List<GoogleApi.MailSummary> mail = List.of();
        List<GoogleApi.CalendarEvent> events = List.of();
        boolean readSomething = false;
        boolean mailRead = false;
        if (gmailLevel.atLeast(ConnectionLevel.READ)) {
            Instant since = state.getMailSeenUntil() == null
                    ? now.minus(MAIL_LOOKBACK_FIRST)
                    : max(state.getMailSeenUntil(), now.minus(MAIL_LOOKBACK_MAX));
            String query = "in:inbox -category:promotions -category:social after:" + since.getEpochSecond();
            try {
                mail = connections.withGoogle(userId, GoogleSource.GMAIL, ConnectionLevel.READ,
                        token -> google.searchMail(token, query, MAX_MAIL));
                readSomething = true;
                mailRead = true;
            } catch (BusinessException e) {
                log.warn("The pass could not read mail for user {}: {}", userId, e.getErrorKey());
            }
        }
        if (calendarLevel.atLeast(ConnectionLevel.READ)) {
            Instant from = today.atStartOfDay(zone).toInstant();
            Instant to = today.plusDays(DAYS_AHEAD + 1L).atStartOfDay(zone).toInstant();
            try {
                events = connections.withGoogle(userId, GoogleSource.GOOGLE_CALENDAR, ConnectionLevel.READ,
                        token -> google.listEvents(token, from, to, zone, MAX_EVENTS));
                readSomething = true;
            } catch (BusinessException e) {
                log.warn("The pass could not read the calendar for user {}: {}", userId, e.getErrorKey());
            }
        }
        if (!readSomething) {
            return Outcome.UNAVAILABLE;
        }

        List<GoogleApi.CalendarEvent> changed = events.stream()
                .filter(event -> lastRun == null || event.updated() == null || event.updated().isAfter(lastRun))
                .toList();
        boolean nothingNew = mail.isEmpty() && changed.isEmpty();
        boolean nothingAtAll = mail.isEmpty() && events.isEmpty();
        if (manual ? nothingAtAll : nothingNew) {
            remember(state, user, now, manual, mailRead, false, null);
            return Outcome.QUIET;
        }

        String data = dataBlock(user, today, zone, mail, events, changed);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("language", UserLanguage.forPrompt(user));
        params.put("today", today.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + today);
        params.put("now", ZonedDateTime.ofInstant(now, zone).toLocalTime().format(HOUR_MINUTE));
        params.put("eventsRule", calendarLevel == ConnectionLevel.ACT
                ? "Use it only when the event has to be seen by other calendars; otherwise prefer BEYOU_TASK."
                : "The person has not allowed this: never use this kind.");
        params.put("repliesRule", gmailLevel == ConnectionLevel.ACT
                ? "Only when a person clearly waits for a short answer the data lets you write."
                : "The person has not allowed this: never use this kind.");

        AgentPassAi.Payload payload;
        try {
            payload = ai.decide(params, data);
        } catch (RuntimeException e) {
            log.error("The pass's model call failed for user {}", userId, e);
            // The mail was not looked at, so the mark stays where it was and the next pass reads it.
            return Outcome.UNAVAILABLE;
        }
        String message = payload == null || payload.message() == null ? "" : payload.message().strip();
        if (payload == null || Boolean.TRUE.equals(payload.quiet()) || message.isEmpty()) {
            remember(state, user, now, manual, mailRead, false, null);
            return Outcome.QUIET;
        }
        if (message.length() > MESSAGE_MAX) {
            message = message.substring(0, MESSAGE_MAX);
        }

        UUID chatId = updatesChat(state, user);
        List<AgentSegment> segments = new ArrayList<>();
        segments.add(AgentSegment.text(message));
        List<String> queuedTitles = new ArrayList<>();
        List<UUID> queuedIds = new ArrayList<>();
        for (QueuedProposal queued : queue(user, payload.proposals(), mail, calendarLevel, gmailLevel, chatId)) {
            segments.add(AgentSegment.tool(queued.tool(), null, List.of("approvals"), null, null, null,
                    queued.approval().id()));
            queuedTitles.add(queued.approval().title());
            queuedIds.add(queued.approval().id());
        }
        messages.recordAssistantNote(chatId, segments);
        // The model's own window of this conversation, so a reply typed there has the note in
        // front of it. A user line goes first: some providers refuse a window that opens with
        // the assistant speaking.
        String remembered = queuedTitles.isEmpty() ? message
                : message + "\n\n(Waiting for the person's approval: " + String.join("; ", queuedTitles) + ")";
        chatMemory.add(chatId.toString(), List.of(
                new UserMessage("(Beyou ran the assistant's own check of new mail and the calendar.)"),
                new AssistantMessage(remembered)));
        chatService.touch(chatId, user.getId());
        remember(state, user, now, manual, mailRead, true, chatId);
        log.info("The pass wrote a note for user {} with {} proposals", userId, queuedTitles.size());
        if (!manual) {
            // A run the person started has them looking at the app already. Never throws.
            push.noteWritten(user, chatId, queuedIds);
        }
        return Outcome.POSTED;
    }

    private void remember(AgentProactive state, User user, Instant now, boolean manual, boolean mailRead,
            boolean posted, UUID chatId) {
        state.setLastRunAt(now);
        if (mailRead) {
            // Only when the mailbox was read: a pass that could not reach Gmail leaves the mark
            // alone, so the mail it missed is still new next time.
            state.setMailSeenUntil(now);
        }
        if (!manual) {
            state.setLastRunDay(UserDateResolver.today(user));
        }
        if (posted) {
            state.setUnread(true);
            state.setUpdatesChatId(chatId);
        }
        state.setUpdatedAt(now);
        proactive.save(state);
    }

    /** The conversation the pass writes into: the one from before while it still exists, else a new one. */
    private UUID updatesChat(AgentProactive state, User user) {
        if (state.getUpdatesChatId() != null) {
            try {
                return chatService.getChat(state.getUpdatesChatId(), user.getId()).getId();
            } catch (BusinessException e) {
                // The person deleted it. A new one takes its place.
            }
        }
        String title = "pt".equals(UserLanguage.forPrompt(user)) ? "Novidades do assistente" : "Assistant updates";
        return chatService.createChat(title, user.getId()).id();
    }

    // ---- what the model reads ----

    private String dataBlock(User user, LocalDate today, ZoneId zone, List<GoogleApi.MailSummary> mail,
            List<GoogleApi.CalendarEvent> events, List<GoogleApi.CalendarEvent> changed) {
        LocalDate last = today.plusDays(DAYS_AHEAD);
        StringBuilder body = new StringBuilder();
        body.append("NEW MAIL (arrived since the last check)\n");
        if (mail.isEmpty()) {
            body.append("- None.\n");
        }
        for (GoogleApi.MailSummary message : mail) {
            body.append("- id ").append(message.id())
                    .append(" | from ").append(OutsideData.inline(message.from(), 120))
                    .append(" | received ").append(message.date() == null ? "?" : when(message.date(), zone))
                    .append(" | subject: ").append(OutsideData.inline(message.subject(), 150))
                    .append(" | preview: ").append(OutsideData.inline(message.snippet(), 240))
                    .append('\n');
        }
        body.append("\nGOOGLE CALENDAR (today and the next two days)\n");
        if (events.isEmpty()) {
            body.append("- Nothing.\n");
        }
        for (GoogleApi.CalendarEvent event : events) {
            body.append("- ").append(dayLabel(event.date())).append(": ")
                    .append(event.allDay() ? "all day" : event.start().format(HOUR_MINUTE) + " to "
                            + (event.end() == null ? "?" : event.end().format(HOUR_MINUTE)))
                    .append(" ").append(OutsideData.inline(event.title(), 150));
            if (event.location() != null) {
                body.append(" (at ").append(OutsideData.inline(event.location(), 100)).append(')');
            }
            if (changed.contains(event)) {
                body.append(" [new or changed since the last check]");
            }
            body.append('\n');
        }
        body.append("\nBEYOU ROUTINE (the blocks of each day)\n");
        Map<LocalDate, List<BeyouAgenda.RoutineBlock>> blocks = agenda.routineBlocks(user.getId(), today, last);
        if (blocks.isEmpty()) {
            body.append("- No routine on these days.\n");
        }
        blocks.forEach((day, list) -> {
            body.append("- ").append(dayLabel(day)).append(": ");
            List<String> parts = new ArrayList<>();
            for (BeyouAgenda.RoutineBlock block : list) {
                parts.add(OutsideData.inline(block.section(), 60)
                        + (block.start() == null ? "" : " " + block.start() + " to " + block.end()));
            }
            body.append(String.join("; ", parts)).append('\n');
        });
        body.append("\nBEYOU CALENDAR TASKS\n");
        List<CalendarTaskResponseDTO> tasks = agenda.tasks(user, today, last);
        if (tasks.isEmpty()) {
            body.append("- None.\n");
        }
        for (CalendarTaskResponseDTO task : tasks) {
            body.append("- ").append(dayLabel(task.date()))
                    .append(task.time() == null ? "" : " " + task.time().format(HOUR_MINUTE))
                    .append(" ").append(OutsideData.inline(task.title(), 120))
                    .append(task.completed() ? " (done)" : " (open)").append('\n');
        }
        body.append("\nPROPOSALS ALREADY WAITING\n");
        List<ApprovalDTO> waiting = approvals.list(user.getId()).pending();
        if (waiting.isEmpty()) {
            body.append("- None.\n");
        }
        for (ApprovalDTO approval : waiting) {
            body.append("- ").append(approval.kind()).append(" \"")
                    .append(OutsideData.inline(approval.title(), 120)).append("\"\n");
        }
        return OutsideData.wrap(body.toString());
    }

    private static String dayLabel(LocalDate date) {
        return date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + date;
    }

    private static String when(Instant instant, ZoneId zone) {
        ZonedDateTime at = ZonedDateTime.ofInstant(instant, zone);
        return at.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " "
                + at.toLocalTime().truncatedTo(ChronoUnit.MINUTES).format(HOUR_MINUTE);
    }

    // ---- what the model proposed, checked ----

    private record QueuedProposal(String tool, ApprovalDTO approval) {}

    private List<QueuedProposal> queue(User user, List<AgentPassAi.Proposal> proposals,
            List<GoogleApi.MailSummary> mail, ConnectionLevel calendarLevel, ConnectionLevel gmailLevel, UUID chatId) {
        List<QueuedProposal> queued = new ArrayList<>();
        if (proposals == null) {
            return queued;
        }
        for (AgentPassAi.Proposal proposal : proposals) {
            if (queued.size() == MAX_PROPOSALS) {
                break;
            }
            if (proposal == null || proposal.kind() == null) {
                continue;
            }
            try {
                switch (proposal.kind().strip().toUpperCase(Locale.ROOT)) {
                    case "BEYOU_TASK" -> queued.add(new QueuedProposal("queueCalendarTask",
                            approvals.queueTask(user, proposal.title(), date(proposal.date()), time(proposal.time()),
                                    proposal.note(), proposal.reason(), ApprovalOrigin.PASS, chatId).approval()));
                    case "GOOGLE_EVENT" -> {
                        if (calendarLevel == ConnectionLevel.ACT) {
                            queued.add(new QueuedProposal("queueGoogleCalendarEvent",
                                    approvals.queueEvent(user, proposal.title(), date(proposal.date()),
                                            time(proposal.start()), time(proposal.end()), proposal.note(), null,
                                            proposal.reason(), ApprovalOrigin.PASS, chatId).approval()));
                        }
                    }
                    case "EMAIL_REPLY" -> {
                        String to = gmailLevel == ConnectionLevel.ACT ? replyAddress(proposal.replyToMessageId(), mail) : null;
                        if (to != null) {
                            queued.add(new QueuedProposal("queueEmail",
                                    approvals.queueMail(user, List.of(to), proposal.subject(), proposal.body(),
                                            proposal.replyToMessageId().strip(), proposal.reason(),
                                            ApprovalOrigin.PASS, chatId).approval()));
                        }
                    }
                    default -> log.warn("The pass's model proposed an unknown kind");
                }
            } catch (IllegalArgumentException | BusinessException e) {
                // A proposal that does not hold up is left out. The note still goes.
                log.warn("A proposal of the pass was dropped: {}", e.getMessage());
            }
        }
        return queued;
    }

    /**
     * Where a reply goes: the address the answered mail came from, read from the batch. Null
     * when the id is not one of the batch's or the sender is an automatic one. The model never
     * chooses a recipient.
     */
    static String replyAddress(String messageId, List<GoogleApi.MailSummary> mail) {
        if (messageId == null) {
            return null;
        }
        for (GoogleApi.MailSummary message : mail) {
            if (message.id() != null && message.id().equals(messageId.strip()) && message.from() != null) {
                String from = message.from().strip();
                Matcher bracketed = ADDRESS_IN_HEADER.matcher(from);
                String address = bracketed.find() ? bracketed.group(1) : from;
                if (!address.contains("@") || address.contains(" ") || AUTOMATIC_SENDER.matcher(address).find()) {
                    return null;
                }
                return address;
            }
        }
        return null;
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Not a date: " + value);
        }
    }

    private static LocalTime time(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalTime.parse(value.strip(), DateTimeFormatter.ofPattern("H:mm[:ss]")).truncatedTo(ChronoUnit.MINUTES);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Not a time: " + value);
        }
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    /** Test seam. */
    void setClock(Clock clock) {
        this.clock = clock;
    }
}
