package beyou.beyouapp.backend.integration.connections;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;

import beyou.beyouapp.backend.domain.aiAgent.chat.AgentMessageService;
import beyou.beyouapp.backend.domain.aiAgent.chat.ChatService;
import beyou.beyouapp.backend.domain.aiAgent.chat.dto.AgentMessageDTO;
import beyou.beyouapp.backend.domain.aiAgent.chat.dto.AgentSegment;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalKind;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.domain.connections.pass.AgentHomeDTO;
import beyou.beyouapp.backend.domain.connections.pass.AgentHomeService;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassAi.Payload;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassAi.Proposal;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassService;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassService.Outcome;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;

/**
 * The assistant's own check of new mail and the calendar. Most of it is about restraint: when
 * it stays quiet, what a model's answer is allowed to turn into, and that a reply can only go
 * back to the person who wrote.
 *
 * <p>The model call is a mock ({@code passAi}); Google is the in-memory stand-in, whose mailbox
 * holds a mail from Ana Costa ({@code fakemail1}) and one from a gym ({@code fakemail2}).
 */
class AgentPassIT extends ConnectionsITBase {

    private static final String TOMORROW = LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();

    @Autowired private AgentPassService pass;
    @Autowired private AgentHomeService home;
    @Autowired private AgentMessageService messages;
    @Autowired private ChatService chatService;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    private static Proposal task(String title) {
        return new Proposal("BEYOU_TASK", title, "A mail implies it", TOMORROW, "09:30", null, null, "note", null,
                null, null);
    }

    private static Proposal event(String title) {
        return new Proposal("GOOGLE_EVENT", title, "Others need to see it", TOMORROW, null, "15:00", "15:30", null,
                null, null, null);
    }

    private static Proposal reply(String messageId, String subject) {
        return new Proposal("EMAIL_REPLY", null, "Ana waits for an answer", null, null, null, null, null, messageId,
                subject, "15:00 works for me.");
    }

    private void theModelAnswers(Payload payload) {
        when(passAi.decide(any(), anyString())).thenReturn(payload);
    }

    private List<AgentSegment> theNote(User owner) {
        UUID chatId = home.home(owner.getId()).proactive().updatesChatId();
        List<AgentMessageDTO> transcript = messages.getMessages(chatId);
        assertThat(transcript).isNotEmpty();
        return transcript.get(transcript.size() - 1).segments();
    }

    // ---- when it does not run ----

    @Test
    @DisplayName("with nothing connected there is nothing to check and the model is never asked")
    void nothingConnected() {
        assertThat(pass.run(user, true)).isEqualTo(Outcome.UNAVAILABLE);

        verifyNoInteractions(passAi);
        AgentHomeDTO state = home.home(user.getId());
        assertThat(state.proactive().available()).isFalse();
        assertThat(state.proactive().enabled()).isFalse();
    }

    @Test
    @DisplayName("the check cannot be switched on before something is connected, and can afterwards")
    void theSwitch() {
        assertThatThrownBy(() -> home.setEnabled(user.getId(), true))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorKey()).isEqualTo(ErrorKey.CONNECTION_NOT_CONNECTED));

        connect(user, READ, OFF);

        AgentHomeDTO on = home.setEnabled(user.getId(), true);
        assertThat(on.proactive().available()).isTrue();
        assertThat(on.proactive().enabled()).isTrue();
        assertThat(home.setEnabled(user.getId(), false).proactive().enabled()).isFalse();
    }

    // ---- quiet ----

    @Test
    @DisplayName("a quiet answer writes nothing, and still remembers the mail was looked at")
    void quiet() {
        connect(user, READ, READ);
        theModelAnswers(new Payload(true, "", List.of()));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.QUIET);

        AgentHomeDTO state = home.home(user.getId());
        assertThat(state.proactive().updatesChatId()).isNull();
        assertThat(state.proactive().unread()).isFalse();
        assertThat(state.proactive().lastRunAt()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT mail_seen_until IS NOT NULL FROM agent_proactive WHERE user_id = ?",
                Boolean.class, user.getId())).isTrue();
        assertThat(count("agent_approvals", user)).isZero();
    }

    @Test
    @DisplayName("an answer with proposals and no message is quiet too: nothing is queued behind the person's back")
    void proposalsWithoutAMessage() {
        connect(user, READ, READ);
        theModelAnswers(new Payload(false, "  ", List.of(task("Sneaky " + tag))));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.QUIET);

        assertThat(count("agent_approvals", user)).isZero();
    }

    @Test
    @DisplayName("when the model call fails nothing is marked as looked at, so the next check reads the same mail")
    void aFailedModelCall() {
        connect(user, READ, READ);
        when(passAi.decide(any(), anyString())).thenThrow(new IllegalStateException("No answer within the pass budget"));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.UNAVAILABLE);

        assertThat(count("agent_proactive", user)).isZero();
    }

    @Test
    @DisplayName("the scheduled check asks the model only when something is new since the last one")
    void theScheduledCheckSkipsAnUnchangedDay() {
        // Calendar only: the stand-in's events were last changed three days ago.
        connect(user, READ, OFF);
        theModelAnswers(new Payload(true, "", List.of()));

        assertThat(pass.run(user, false)).isEqualTo(Outcome.QUIET);
        assertThat(pass.run(user, false)).isEqualTo(Outcome.QUIET);

        verify(passAi, times(1)).decide(any(), anyString());
        assertThat(jdbc.queryForObject("SELECT last_run_day FROM agent_proactive WHERE user_id = ?", LocalDate.class,
                user.getId())).isEqualTo(LocalDate.now(ZoneOffset.UTC));

        // Asked for by hand, it looks again even though nothing changed.
        assertThat(pass.run(user, true)).isEqualTo(Outcome.QUIET);
        verify(passAi, times(2)).decide(any(), anyString());
    }

    // ---- a note ----

    @Test
    @DisplayName("a note lands in its own conversation with a card for what it proposes, and the page shows it as unread")
    void aNote() {
        connect(user, READ, READ);
        theModelAnswers(new Payload(false, "Ana asked to move Thursday's call to 15:00.", List.of(task("Reply to Ana " + tag))));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        AgentHomeDTO state = home.home(user.getId());
        assertThat(state.proactive().unread()).isTrue();
        assertThat(state.pendingApprovals()).isEqualTo(1);
        UUID chatId = state.proactive().updatesChatId();
        assertThat(chatService.getChat(chatId, user.getId()).getTitle()).isEqualTo("Assistant updates");

        List<AgentSegment> note = theNote(user);
        assertThat(note).hasSize(2);
        assertThat(note.get(0).text()).isEqualTo("Ana asked to move Thursday's call to 15:00.");
        ApprovalDTO queued = approvals.list(user.getId()).pending().get(0);
        assertThat(note.get(1).tool()).isEqualTo("queueCalendarTask");
        assertThat(note.get(1).approvalId()).isEqualTo(queued.id());
        assertThat(queued.kind()).isEqualTo(ApprovalKind.CALENDAR_TASK);
        assertThat(queued.origin()).isEqualTo(ApprovalOrigin.PASS);
        assertThat(queued.detail()).containsEntry("time", "09:30");
        // Proposed, not done.
        assertThat(count("calendar_tasks", user)).isZero();

        assertThat(home.seen(user.getId()).proactive().unread()).isFalse();
    }

    @Test
    @DisplayName("the next note goes into the same conversation, and a deleted one is replaced")
    void theSameConversation() {
        connect(user, READ, OFF);
        theModelAnswers(new Payload(false, "First note.", List.of()));
        pass.run(user, true);
        UUID first = home.home(user.getId()).proactive().updatesChatId();

        theModelAnswers(new Payload(false, "Second note.", List.of()));
        pass.run(user, true);

        assertThat(home.home(user.getId()).proactive().updatesChatId()).isEqualTo(first);
        assertThat(messages.getMessages(first)).hasSize(2);

        chatService.deleteChat(first, user.getId());
        theModelAnswers(new Payload(false, "Third note.", List.of()));
        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        assertThat(home.home(user.getId()).proactive().updatesChatId()).isNotNull().isNotEqualTo(first);
    }

    @Test
    @DisplayName("an account in Portuguese gets its conversation named in Portuguese")
    void portuguese() {
        User pt = account("pt");
        connect(pt, READ, OFF);
        theModelAnswers(new Payload(false, "Amanhã o dentista cai em cima do treino.", List.of()));

        assertThat(pass.run(pt, true)).isEqualTo(Outcome.POSTED);

        UUID chatId = home.home(pt.getId()).proactive().updatesChatId();
        assertThat(chatService.getChat(chatId, pt.getId()).getTitle()).isEqualTo("Novidades do assistente");
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.captor();
        verify(passAi).decide(params.capture(), anyString());
        assertThat(params.getValue()).containsEntry("language", "pt");
    }

    // ---- what a model's answer may turn into ----

    @Test
    @DisplayName("while an app is read-only, proposals that would act in it are dropped and the note still goes")
    void readOnlyDropsActingProposals() {
        connect(user, READ, READ);
        theModelAnswers(new Payload(false, "Two things today.",
                List.of(event("Call with Ana " + tag), reply("fakemail1", "Re: Thursday " + tag), task("Renew gym " + tag))));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        assertThat(approvals.list(user.getId()).pending()).extracting(ApprovalDTO::kind)
                .containsExactly(ApprovalKind.CALENDAR_TASK);
        assertThat(theNote(user)).hasSize(2);
    }

    @Test
    @DisplayName("a reply goes to whoever wrote the mail it answers, and to nobody when that mail was not in the batch")
    void aReplyOnlyGoesBackToTheSender() {
        connect(user, ACT, ACT);
        theModelAnswers(new Payload(false, "Ana waits for an answer.", List.of(
                reply("fakemail1", "Re: Thursday " + tag),
                reply("someOtherMessage", "Re: Invoice " + tag),
                reply(null, "Hello " + tag))));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        List<ApprovalDTO> pending = approvals.list(user.getId()).pending();
        assertThat(pending).hasSize(1);
        ApprovalDTO queued = pending.get(0);
        assertThat(queued.kind()).isEqualTo(ApprovalKind.GMAIL_SEND);
        assertThat(queued.detail()).containsEntry("to", List.of("ana@example.com"))
                .containsEntry("replyToMessageId", "fakemail1")
                .containsEntry("body", "15:00 works for me.");
        // Still only a proposal.
        assertThat(google.sentMail()).noneMatch(mail -> mail.subject().contains(tag));
    }

    @Test
    @DisplayName("with the calendar at read and act, an event proposal is queued and nothing is added yet")
    void anEventProposal() {
        connect(user, ACT, OFF);
        theModelAnswers(new Payload(false, "The call needs a slot.", List.of(event("Call with Ana " + tag))));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        ApprovalDTO queued = approvals.list(user.getId()).pending().get(0);
        assertThat(queued.kind()).isEqualTo(ApprovalKind.GOOGLE_CALENDAR_EVENT);
        assertThat(queued.detail()).containsEntry("start", "15:00").containsEntry("end", "15:30");
        assertThat(theNote(user).get(1).tool()).isEqualTo("queueGoogleCalendarEvent");
        assertThat(google.insertedEvents()).noneMatch(added -> added.title().contains(tag));
    }

    @Test
    @DisplayName("at most three proposals are kept, and one that does not hold up is left out")
    void proposalsAreCapped() {
        connect(user, READ, READ);
        List<Proposal> many = new ArrayList<>();
        many.add(new Proposal("BEYOU_TASK", "No date " + tag, null, "not-a-date", null, null, null, null, null, null, null));
        many.add(new Proposal("SOMETHING_ELSE", "Unknown " + tag, null, TOMORROW, null, null, null, null, null, null, null));
        many.add(null);
        for (int i = 0; i < 5; i++) {
            many.add(task("Task " + i + " " + tag));
        }
        theModelAnswers(new Payload(false, "A full day.", many));

        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        assertThat(approvals.list(user.getId()).pending()).extracting(ApprovalDTO::title)
                .containsExactly("Task 0 " + tag, "Task 1 " + tag, "Task 2 " + tag);
        assertThat(theNote(user)).hasSize(4);
    }

    @Test
    @DisplayName("a very long note is cut")
    void aLongNoteIsCut() {
        connect(user, READ, OFF);
        theModelAnswers(new Payload(false, "x".repeat(5000), List.of()));

        pass.run(user, true);

        assertThat(theNote(user).get(0).text()).hasSize(1200);
    }

    // ---- what the model is shown ----

    @Test
    @DisplayName("the model reads the mail and the calendar as fenced data beside the Beyou routine")
    void whatTheModelReads() {
        connect(user, READ, READ);
        theModelAnswers(new Payload(true, "", List.of()));

        pass.run(user, true);

        ArgumentCaptor<String> data = ArgumentCaptor.captor();
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.captor();
        verify(passAi).decide(params.capture(), data.capture());
        assertThat(data.getValue().strip()).startsWith("<data>").endsWith("</data>")
                .contains("NEW MAIL", "id fakemail1", "Ana Costa", "Can we move Thursday's call?")
                .contains("GOOGLE CALENDAR", "Team sync", "BEYOU ROUTINE", "BEYOU CALENDAR TASKS",
                        "PROPOSALS ALREADY WAITING");
        // Read-only on both: the prompt tells the model not to propose either kind.
        assertThat(params.getValue().get("eventsRule").toString()).contains("never use this kind");
        assertThat(params.getValue().get("repliesRule").toString()).contains("never use this kind");
        assertThat(params.getValue()).containsKeys("language", "today", "now");
    }

    @Test
    @DisplayName("with Gmail off no mail is read at all")
    void gmailOffReadsNoMail() {
        connect(user, READ, OFF);
        theModelAnswers(new Payload(true, "", List.of()));

        pass.run(user, true);

        ArgumentCaptor<String> data = ArgumentCaptor.captor();
        verify(passAi).decide(any(), data.capture());
        assertThat(data.getValue()).doesNotContain("Ana Costa", "fakemail1").contains("Team sync");
        assertThat(jdbc.queryForObject("SELECT mail_seen_until IS NULL FROM agent_proactive WHERE user_id = ?",
                Boolean.class, user.getId())).isTrue();
    }
}
