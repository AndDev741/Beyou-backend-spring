package beyou.beyouapp.backend.domain.aiAgent;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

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
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The assistant's tools for apps outside Beyou: reading Google Calendar and Gmail, and putting
 * an event or an email in the approval queue.
 *
 * <p><b>No tool here changes anything outside Beyou.</b> The two that sound like they do,
 * {@code queueGoogleCalendarEvent} and {@code queueEmail}, write a row in Beyou's own
 * approval queue and return at once. The event is created and the mail is sent by
 * {@code ApprovalService.approve}, which only a signed-in person's request reaches.
 *
 * <p><b>Refusals are answers.</b> When nothing is connected, the level is too low or Google
 * says no, the tool returns a result that says what the person can do about it. An exception
 * would reach the model as a bare failure and the person as a red chip with no explanation.
 *
 * <p>The three reading tools hand the model text that other people wrote. Their results carry
 * {@link OutsideData#NOTICE}, and reading any of them marks the turn
 * ({@link OutsideContentGuard}), after which the tools that edit or delete are refused until
 * the person's next message.
 *
 * <p>Kept apart from {@link Tools} so the Google side can be read in one sitting.
 * {@code AgentToolCountTest} counts both classes.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ConnectionTools {

    private static final int CALENDAR_MAX_DAYS = 14;
    private static final int CALENDAR_MAX_EVENTS = 100;
    private static final int MAIL_DEFAULT = 10;
    private static final int MAIL_MAX = 20;
    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter TOOL_TIME = DateTimeFormatter.ofPattern("H:mm[:ss]");
    private static final DateTimeFormatter LOCAL_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
    /**
     * Where the person changes a connection. The link is the Second Brain page because both
     * clients have that screen; the assistant has no page of its own to link, and a link to
     * {@code /assistant} sent the phone to a route it does not have.
     */
    private static final String CONNECT_HINT = "They connect it and choose the level under \"Connected apps\", "
            + GoogleConnectionService.CONNECTED_APPS_PLACE + ": link [Connected apps](/second-brain).";
    /** Where the person answers a proposal. They are already there, so there is nothing to link. */
    private static final String WAITING_PLACE = "under \"Waiting for you\" at the top of the assistant, where this "
            + "conversation is. Do not link it.";

    private final GoogleConnectionService connections;
    private final GoogleApi google;
    private final ApprovalService approvals;
    private final BeyouAgenda agenda;
    private final UserService userService;

    // ---- reading ----

    @Tool(description = "Read the user's Google Calendar (their primary calendar) for a range of days, next to "
            + "their Beyou routine blocks and Beyou calendar tasks for the same days, so clashes can be seen. "
            + "At most 14 days. Events come with title, start and end, place and how many people are invited. "
            + "Read only. Only works when the user connected Google and allowed Google Calendar")
    Map<String, Object> getGoogleCalendar(
            @ToolParam(description = "First day as yyyy-MM-dd. Omit for the user's today", required = false) String from,
            @ToolParam(description = "Last day as yyyy-MM-dd. Omit for two days after the first", required = false) String to,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        LocalDate start = orToday(parseDate(from, "from"), user);
        LocalDate asked = parseDate(to, "to");
        LocalDate end = asked == null ? start.plusDays(2) : asked;
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("to is before from");
        }
        if (end.isAfter(start.plusDays(CALENDAR_MAX_DAYS - 1L))) {
            end = start.plusDays(CALENDAR_MAX_DAYS - 1L);
        }
        ZoneId zone = UserDateResolver.zoneOf(user);
        LocalDate last = end;
        log.info("AI agent is reading Google Calendar for user: {} from {} to {}", user.getId(), start, last);
        List<GoogleApi.CalendarEvent> events;
        try {
            events = connections.withGoogle(user.getId(), GoogleSource.GOOGLE_CALENDAR, ConnectionLevel.READ,
                    token -> google.listEvents(token, start.atStartOfDay(zone).toInstant(),
                            last.plusDays(1).atStartOfDay(zone).toInstant(), zone, CALENDAR_MAX_EVENTS));
        } catch (BusinessException e) {
            return refusal(e, "Google Calendar");
        }
        OutsideContentGuard.markRead(toolContext);

        Map<LocalDate, List<BeyouAgenda.RoutineBlock>> blocks = agenda.routineBlocks(user.getId(), start, last);
        List<CalendarTaskResponseDTO> tasks = agenda.tasks(user, start, last);
        List<Map<String, Object>> days = new ArrayList<>();
        for (LocalDate day = start; !day.isAfter(last); day = day.plusDays(1)) {
            LocalDate current = day;
            List<Map<String, Object>> dayEvents = events.stream()
                    .filter(event -> !current.isBefore(event.date()) && !current.isAfter(event.endDate()))
                    .map(ConnectionTools::eventRow)
                    .toList();
            List<BeyouAgenda.RoutineBlock> dayBlocks = blocks.getOrDefault(day, List.of());
            List<Map<String, Object>> dayTasks = tasks.stream()
                    .filter(task -> task.date().equals(current))
                    .map(ConnectionTools::taskRow)
                    .toList();
            if (dayEvents.isEmpty() && dayBlocks.isEmpty() && dayTasks.isEmpty()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", day.toString());
            row.put("weekday", day.getDayOfWeek().toString());
            row.put("googleEvents", dayEvents);
            if (!dayBlocks.isEmpty()) {
                row.put("beyouRoutine", dayBlocks);
            }
            if (!dayTasks.isEmpty()) {
                row.put("beyouCalendarTasks", dayTasks);
            }
            days.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notice", OutsideData.NOTICE);
        result.put("from", start.toString());
        result.put("to", last.toString());
        result.put("timezone", zone.getId());
        result.put("days", days);
        return result;
    }

    @Tool(description = "Search the user's Gmail. Returns, newest first, each message's id, sender, subject, "
            + "date, a short preview and whether it is unread; never the full text (readGmailMessage reads "
            + "one). The query uses Gmail's own search words: is:unread, from:ana, newer_than:2d, "
            + "subject:invoice, has:attachment, in:inbox. Read only. Only works when the user connected "
            + "Google and allowed Gmail")
    Map<String, Object> searchGmail(
            @ToolParam(description = "Gmail search. Omit for the newest mail in the inbox, promotions and "
                    + "social left out", required = false) String query,
            @ToolParam(description = "How many messages, 1 to 20. Omit for 10", required = false) Integer max,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        String search = query == null || query.isBlank()
                ? "in:inbox -category:promotions -category:social" : query.strip();
        if (search.length() > 300) {
            throw new IllegalArgumentException("The query is too long: 300 characters at most");
        }
        int limit = max == null ? MAIL_DEFAULT : Math.max(1, Math.min(MAIL_MAX, max));
        log.info("AI agent is searching Gmail for user: {}", user.getId());
        List<GoogleApi.MailSummary> found;
        try {
            found = connections.withGoogle(user.getId(), GoogleSource.GMAIL, ConnectionLevel.READ,
                    token -> google.searchMail(token, search, limit));
        } catch (BusinessException e) {
            return refusal(e, "Gmail");
        }
        OutsideContentGuard.markRead(toolContext);
        ZoneId zone = UserDateResolver.zoneOf(user);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notice", OutsideData.NOTICE);
        result.put("query", search);
        result.put("messages", found.stream().map(message -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", message.id());
            row.put("from", message.from());
            row.put("subject", message.subject());
            row.put("date", local(message.date(), zone));
            row.put("preview", message.snippet());
            row.put("unread", message.unread());
            return row;
        }).toList());
        return result;
    }

    @Tool(description = "Read one Gmail message in full: sender, recipient, subject, date and the text (long "
            + "messages are cut at 6000 characters; attachments are not read). Takes the id searchGmail "
            + "returned. Read only")
    Map<String, Object> readGmailMessage(
            @ToolParam(description = "The message id from searchGmail") String id,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing id: use an id searchGmail returned");
        }
        log.info("AI agent is reading a Gmail message for user: {}", user.getId());
        GoogleApi.MailMessage message;
        try {
            message = connections.withGoogle(user.getId(), GoogleSource.GMAIL, ConnectionLevel.READ,
                    token -> google.readMail(token, id.strip()));
        } catch (BusinessException e) {
            return refusal(e, "Gmail");
        }
        OutsideContentGuard.markRead(toolContext);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notice", OutsideData.NOTICE);
        result.put("id", message.id());
        result.put("from", message.from());
        result.put("to", message.to());
        result.put("subject", message.subject());
        result.put("date", local(message.date(), UserDateResolver.zoneOf(user)));
        result.put("text", message.body());
        return result;
    }

    // ---- proposing ----

    @Tool(description = "Propose a new event for the user's Google Calendar. Nothing is created now: the "
            + "proposal goes into the user's approval queue and shows as a card with Approve and Reject, and "
            + "you carry on without waiting. Say that it waits for their OK, never that it was added. For "
            + "something only the user needs to remember, createCalendarTask on Beyou's own calendar is "
            + "better and needs no approval. Needs Google Calendar at the level 'read and act'")
    Map<String, Object> queueGoogleCalendarEvent(
            @ToolParam(description = "The event's title, up to 255 characters") String title,
            @ToolParam(description = "The day as yyyy-MM-dd") String date,
            @ToolParam(description = "Start time as HH:mm. Omit for an event that takes the whole day",
                    required = false) String start,
            @ToolParam(description = "End time as HH:mm. Omit for one hour after the start", required = false) String end,
            @ToolParam(description = "A longer description. Omit for none", required = false) String description,
            @ToolParam(description = "Where it happens. Omit for none", required = false) String location,
            @ToolParam(description = "One sentence on why you propose it, shown on the card", required = false) String reason,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        Map<String, Object> blocked = needsAct(user, GoogleSource.GOOGLE_CALENDAR, "Google Calendar",
                "Meanwhile you can offer a task on Beyou's own calendar with createCalendarTask.");
        if (blocked != null) {
            return blocked;
        }
        LocalDate day = parseDate(date, "date");
        if (day == null) {
            throw new IllegalArgumentException("Missing date: send the day as yyyy-MM-dd");
        }
        try {
            ApprovalService.Queued queued = approvals.queueEvent(user, title, day, parseTime(start, "start"),
                    parseTime(end, "end"), description, location, reason, ApprovalOrigin.CHAT, chatId(toolContext));
            return queuedResult(queued, toolContext);
        } catch (BusinessException e) {
            return refusal(e, "Google Calendar");
        }
    }

    @Tool(description = "Propose an email sent from the user's own Gmail address, plain text. Nothing is sent "
            + "now: the proposal goes into the user's approval queue and shows as a card with the full text and "
            + "Approve and Reject, and you carry on without waiting. Say that it waits for their OK, never "
            + "that it was sent. Write it as the user would, in their voice and language. Only to addresses "
            + "the user named or that wrote to them. Needs Gmail at the level 'read and act'")
    Map<String, Object> queueEmail(
            @ToolParam(description = "Recipients: bare email addresses, at most 5") List<String> to,
            @ToolParam(description = "The subject line") String subject,
            @ToolParam(description = "The full text of the email, up to 5000 characters") String body,
            @ToolParam(description = "When this answers a message: its id from searchGmail, so the reply lands in "
                    + "the same conversation. Omit for a new email", required = false) String replyToMessageId,
            @ToolParam(description = "One sentence on why you propose it, shown on the card", required = false) String reason,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        Map<String, Object> blocked = needsAct(user, GoogleSource.GMAIL, "Gmail", "");
        if (blocked != null) {
            return blocked;
        }
        try {
            ApprovalService.Queued queued = approvals.queueMail(user, to, subject, body, replyToMessageId, reason,
                    ApprovalOrigin.CHAT, chatId(toolContext));
            return queuedResult(queued, toolContext);
        } catch (BusinessException e) {
            return refusal(e, "Gmail");
        }
    }

    @Tool(description = "List what is in the user's approval queue: the proposals still waiting for their "
            + "answer, and what happened to the recent ones (done, rejected, expired, failed). Use it before "
            + "proposing the same thing again and when the user asks what is waiting. Read only")
    Map<String, Object> getPendingApprovals(ToolContext toolContext) {
        User user = loadUser(toolContext);
        var all = approvals.list(user.getId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pending", all.pending().stream().map(ConnectionTools::approvalRow).toList());
        result.put("recent", all.recent().stream().limit(10).map(ConnectionTools::approvalRow).toList());
        result.put("where", "The user answers them " + WAITING_PLACE);
        return result;
    }

    // ---- shapes ----

    private Map<String, Object> queuedResult(ApprovalService.Queued queued, ToolContext toolContext) {
        ToolDisplay display = ToolDisplay.of(toolContext);
        if (display != null) {
            display.approval(queued.approval().id());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", queued.alreadyWaiting()
                ? "The same proposal was already waiting for the user's answer; nothing new was queued"
                : "Queued for the user's approval. Nothing has happened yet: it runs when they approve it");
        result.put("proposal", approvalRow(queued.approval()));
        return result;
    }

    private static Map<String, Object> approvalRow(ApprovalDTO approval) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("kind", approval.kind());
        row.put("status", approval.status());
        row.put("title", approval.title());
        row.put("detail", approval.detail());
        if (approval.errorKey() != null) {
            row.put("problem", approval.errorKey());
        }
        return row;
    }

    private static Map<String, Object> eventRow(GoogleApi.CalendarEvent event) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("title", event.title());
        if (event.allDay()) {
            row.put("allDay", true);
            if (!event.endDate().equals(event.date())) {
                row.put("until", event.endDate().toString());
            }
        } else {
            row.put("start", event.start().format(HOUR_MINUTE));
            row.put("end", event.end() == null ? null : event.end().format(HOUR_MINUTE));
            if (!event.endDate().equals(event.date())) {
                row.put("endsOn", event.endDate().toString());
            }
        }
        if (event.location() != null) {
            row.put("location", event.location());
        }
        if (event.attendees() > 0) {
            row.put("peopleInvited", event.attendees());
        }
        if (event.description() != null && !event.description().isBlank()) {
            row.put("description", OutsideData.inline(event.description(), 400));
        }
        return row;
    }

    private static Map<String, Object> taskRow(CalendarTaskResponseDTO task) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("title", task.title());
        row.put("time", task.time() == null ? null : task.time().format(HOUR_MINUTE));
        row.put("done", task.completed());
        return row;
    }

    private static String local(Instant instant, ZoneId zone) {
        return instant == null ? null
                : ZonedDateTime.ofInstant(instant, zone).truncatedTo(ChronoUnit.MINUTES).format(LOCAL_MINUTE);
    }

    /**
     * Refuses a proposal the level does not allow, before anything is queued. Null when it is allowed.
     */
    private Map<String, Object> needsAct(User user, GoogleSource source, String app, String alternative) {
        ConnectionLevel level = connections.level(user.getId(), source);
        if (level == ConnectionLevel.ACT) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notDone", level == ConnectionLevel.OFF
                ? app + " is not connected, or the user switched it off. Nothing was queued."
                : "The user lets Beyou read " + app + " and nothing more. Nothing was queued.");
        result.put("whatTheUserCanDo", "Set " + app + " to \"Read and act\". " + CONNECT_HINT + " " + alternative);
        return result;
    }

    /** A refusal as an answer the model can pass on, with what the person can do about it. */
    private static Map<String, Object> refusal(BusinessException e, String app) {
        Map<String, Object> result = new LinkedHashMap<>();
        switch (e.getErrorKey()) {
            case CONNECTION_NOT_CONNECTED -> {
                result.put("notDone", "No Google account is connected, or Google stopped accepting the stored "
                        + "access. Nothing was read.");
                result.put("whatTheUserCanDo", "Connect Google. " + CONNECT_HINT);
            }
            case CONNECTION_CONSENT_NEEDED -> {
                result.put("notDone", "The user has not allowed Beyou to do this in " + app + ". Nothing was read.");
                result.put("whatTheUserCanDo", "Raise the level for " + app + ". " + CONNECT_HINT);
            }
            case GOOGLE_API_DISABLED -> {
                result.put("notDone", "The " + app + " API is switched off in Beyou's own Google Cloud project. "
                        + "This is a setup problem on Beyou's side, not something the user did.");
                result.put("whatTheUserCanDo", "Nothing from the app. Tell them plainly that Beyou's " + app
                        + " access is not switched on yet at Google and that the Beyou team has to enable it.");
            }
            case GOOGLE_ITEM_NOT_FOUND -> {
                result.put("notDone", "Google has no such item. The id may be wrong or the message was deleted.");
                result.put("whatTheUserCanDo", "Search again with searchGmail and use an id from the result.");
            }
            case APPROVAL_LIMIT_REACHED -> {
                result.put("notDone", "Twenty proposals already wait for the user's answer. Nothing was queued.");
                result.put("whatTheUserCanDo", "Answer the waiting ones first, " + WAITING_PLACE);
            }
            default -> {
                result.put("notDone", "Google did not answer properly this time.");
                result.put("whatTheUserCanDo", "Try again in a moment.");
            }
        }
        return result;
    }

    // ---- arguments ----

    private User loadUser(ToolContext toolContext) {
        return userService.findUserById((UUID) toolContext.getContext().get("userId"));
    }

    private static UUID chatId(ToolContext toolContext) {
        return (UUID) toolContext.getContext().get("chatId");
    }

    private static LocalDate orToday(LocalDate date, User user) {
        return date != null ? date : UserDateResolver.today(user);
    }

    private static LocalDate parseDate(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid " + field + " \"" + value
                    + "\": send a date as YYYY-MM-DD, e.g. 2026-08-30");
        }
    }

    private static LocalTime parseTime(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalTime.parse(value.trim(), TOOL_TIME).truncatedTo(ChronoUnit.MINUTES);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid " + field + " \"" + value
                    + "\": send a time as HH:mm between 00:00 and 23:59, e.g. 07:30");
        }
    }
}
