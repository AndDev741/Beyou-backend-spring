package beyou.beyouapp.backend.domain.aiAgent;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;

import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalKind;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.integration.connections.ConnectionsITBase;

/**
 * The six tools the assistant has for outside apps, called the way the model calls them. What
 * matters here: a refusal is an answer the model can pass on and never an exception, reading
 * marks the turn, and proposing only queues.
 */
class ConnectionToolsIT extends ConnectionsITBase {

    private static final String TOMORROW = LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();

    @Autowired private ConnectionTools tools;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);
    private OutsideContentGuard guard;
    private ToolDisplay display;
    private ToolContext context;
    private UUID chatId;

    @BeforeEach
    void aTurn() {
        guard = new OutsideContentGuard();
        display = new ToolDisplay();
        chatId = UUID.randomUUID();
        Map<String, Object> values = new HashMap<>();
        values.put("userId", user.getId());
        values.put("chatId", chatId);
        values.put(OutsideContentGuard.KEY, guard);
        values.put(ToolDisplay.KEY, display);
        context = new ToolContext(values);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> result, String key) {
        return (List<Map<String, Object>>) result.get(key);
    }

    // ---- reading ----

    @Test
    @DisplayName("with nothing connected every reading tool says so and tells the person where to connect")
    void nothingConnected() {
        for (Map<String, Object> answer : List.of(
                tools.getGoogleCalendar(null, null, context),
                tools.searchGmail(null, null, context),
                tools.readGmailMessage("fakemail1", context))) {
            assertThat(answer).containsKeys("notDone", "whatTheUserCanDo").doesNotContainKey("notice");
            // The one address both clients have. The phone has no /assistant screen.
            assertThat(answer.get("whatTheUserCanDo").toString())
                    .contains("[Connected apps](/second-brain)").doesNotContain("/assistant");
        }
        assertThat(guard.outsideContentRead()).as("nothing from outside was read").isFalse();
    }

    @Test
    @DisplayName("the calendar comes back day by day with the notice that it is other people's text, and marks the turn")
    void readingTheCalendar() {
        connect(user, READ, OFF);

        Map<String, Object> answer = tools.getGoogleCalendar(null, null, context);

        assertThat(answer).containsKeys("notice", "from", "to", "timezone", "days");
        assertThat(rows(answer, "days")).isNotEmpty();
        assertThat(rows(answer, "days").toString()).contains("Team sync", "Dentist");
        assertThat(rows(rows(answer, "days").get(0), "googleEvents").get(0))
                .containsEntry("start", "10:00").containsEntry("end", "10:30").containsEntry("peopleInvited", 4);
        assertThat(guard.outsideContentRead()).isTrue();
        assertThat(guard.refuses("deleteHabit")).isTrue();
    }

    @Test
    @DisplayName("a range the wrong way round is refused, and a long one is cut to fourteen days")
    void calendarRanges() {
        connect(user, READ, OFF);

        assertThatThrownBy(() -> tools.getGoogleCalendar(TOMORROW, LocalDate.now(ZoneOffset.UTC).toString(), context))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.getGoogleCalendar("next week", null, context))
                .isInstanceOf(IllegalArgumentException.class);

        Map<String, Object> answer = tools.getGoogleCalendar("2027-01-01", "2027-03-01", context);
        assertThat(answer).containsEntry("from", "2027-01-01").containsEntry("to", "2027-01-14");
    }

    @Test
    @DisplayName("Gmail is not read through a calendar-only connection")
    void gmailNeedsItsOwnLevel() {
        connect(user, ACT, OFF);

        assertThat(tools.searchGmail("is:unread", 5, context)).containsKey("notDone");
        assertThat(tools.readGmailMessage("fakemail1", context)).containsKey("notDone");
        assertThat(guard.outsideContentRead()).isFalse();
    }

    @Test
    @DisplayName("a search lists messages without their text, and reading one returns it")
    void searchingAndReadingMail() {
        connect(user, OFF, READ);

        Map<String, Object> found = tools.searchGmail(null, 1, context);

        assertThat(found).containsKey("notice");
        assertThat(rows(found, "messages")).hasSize(1);
        assertThat(rows(found, "messages").get(0)).containsEntry("id", "fakemail1")
                .containsEntry("from", "Ana Costa <ana@example.com>").containsEntry("unread", true)
                .doesNotContainKey("text");
        assertThat(guard.outsideContentRead()).isTrue();

        Map<String, Object> message = tools.readGmailMessage(" fakemail1 ", context);
        assertThat(message.get("text").toString()).contains("Could we talk at 15:00 instead?");
        assertThat(message).containsEntry("subject", "Can we move Thursday's call?");

        assertThat(tools.readGmailMessage("nothere", context).get("notDone").toString()).contains("no such item");
        assertThatThrownBy(() -> tools.readGmailMessage(" ", context)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.searchGmail("x".repeat(301), null, context))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- proposing ----

    @Test
    @DisplayName("an event is only queued: the card's id rides on the tool's display and nothing reaches Google")
    void queueingAnEvent() {
        connect(user, ACT, OFF);
        String title = "Dentist " + tag;

        Map<String, Object> answer = tools.queueGoogleCalendarEvent(title, TOMORROW, "18:00", null, null,
                "Main street 12", "You said the check-up is tomorrow", context);

        assertThat(answer.get("success").toString()).contains("Nothing has happened yet");
        ApprovalDTO queued = approvals.list(user.getId()).pending().get(0);
        assertThat(queued.kind()).isEqualTo(ApprovalKind.GOOGLE_CALENDAR_EVENT);
        assertThat(queued.origin()).isEqualTo(ApprovalOrigin.CHAT);
        assertThat(display.fields()).containsEntry("approvalId", queued.id());
        assertThat(jdbc.queryForObject("SELECT chat_id FROM agent_approvals WHERE id = ?", UUID.class, queued.id()))
                .isEqualTo(chatId);
        assertThat(google.insertedEvents()).noneMatch(event -> event.title().equals(title));

        // The model repeating its own call leaves one card.
        Map<String, Object> again = tools.queueGoogleCalendarEvent(title, TOMORROW, "18:00", null, null,
                "Main street 12", "Again", context);
        assertThat(again.get("success").toString()).contains("already waiting");
        assertThat(approvals.pendingCount(user.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("below read and act nothing is queued, and the answer says what the person can change")
    void proposingNeedsTheActLevel() {
        connect(user, READ, READ);

        Map<String, Object> event = tools.queueGoogleCalendarEvent("Dentist " + tag, TOMORROW, "18:00", null, null,
                null, null, context);
        Map<String, Object> mail = tools.queueEmail(List.of("ana@example.com"), "Thursday " + tag, "15:00 works.",
                null, null, context);

        assertThat(event.get("notDone").toString()).contains("read Google Calendar and nothing more");
        assertThat(event.get("whatTheUserCanDo").toString()).contains("Read and act", "createCalendarTask");
        assertThat(mail.get("notDone").toString()).contains("read Gmail and nothing more");
        assertThat(approvals.pendingCount(user.getId())).isZero();
        assertThat(display.fields()).doesNotContainKey("approvalId");
    }

    @Test
    @DisplayName("an email is only queued, with the full text on the card")
    void queueingAMail() {
        connect(user, OFF, ACT);
        String subject = "Thursday " + tag;

        Map<String, Object> answer = tools.queueEmail(List.of("ana@example.com"), subject, "15:00 works for me.",
                "fakemail1", "Ana asked to move the call", context);

        assertThat(answer).containsKey("proposal");
        ApprovalDTO queued = approvals.list(user.getId()).pending().get(0);
        assertThat(queued.kind()).isEqualTo(ApprovalKind.GMAIL_SEND);
        assertThat(queued.detail()).containsEntry("body", "15:00 works for me.")
                .containsEntry("to", List.of("ana@example.com"));
        assertThat(google.sentMail()).noneMatch(sent -> sent.subject().equals(subject));
    }

    @Test
    @DisplayName("a proposal the model got wrong is refused with words it can act on")
    void badArguments() {
        connect(user, ACT, ACT);

        assertThatThrownBy(() -> tools.queueGoogleCalendarEvent("Dentist", null, null, null, null, null, null, context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("yyyy-MM-dd");
        assertThatThrownBy(() -> tools.queueGoogleCalendarEvent("Dentist", TOMORROW, "6pm", null, null, null, null,
                context)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.queueEmail(List.of("Ana Costa"), "Hi", "Body", null, null, context))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(approvals.pendingCount(user.getId())).isZero();
    }

    @Test
    @DisplayName("the queue can be read back: what waits, and what happened to the rest")
    void readingTheQueue() {
        connect(user, ACT, OFF);
        tools.queueGoogleCalendarEvent("Waiting " + tag, TOMORROW, null, null, null, null, null, context);
        tools.queueGoogleCalendarEvent("Rejected " + tag, TOMORROW, "08:00", null, null, null, null, context);
        ApprovalDTO second = approvals.list(user.getId()).pending().get(1);
        approvals.reject(user.getId(), second.id());

        Map<String, Object> answer = tools.getPendingApprovals(context);

        assertThat(rows(answer, "pending")).extracting(row -> row.get("title")).containsExactly("Waiting " + tag);
        assertThat(rows(answer, "recent")).extracting(row -> row.get("title")).containsExactly("Rejected " + tag);
        assertThat(answer.get("where").toString()).contains("Waiting for you").doesNotContain("/assistant");
    }
}
