package beyou.beyouapp.backend.integration.connections;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalKind;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalService.Queued;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalStatus;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalsDTO;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.NewEvent;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.OutgoingMail;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;

/**
 * The approval queue: nothing the assistant proposes outside Beyou happens until its owner says
 * yes, it happens once, and a proposal that cannot run yet keeps waiting instead of failing.
 */
class ApprovalServiceIT extends ConnectionsITBase {

    private static final LocalDate TOMORROW = LocalDate.now(ZoneOffset.UTC).plusDays(1);

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    private static void assertKey(ThrowingCallable call, ErrorKey key) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(key));
    }

    private ApprovalDTO anEvent(User owner, String title) {
        return approvals.queueEvent(owner, title, TOMORROW, LocalTime.of(18, 0), null, "Check-up", "Main street 12",
                "You mentioned it", ApprovalOrigin.CHAT, null).approval();
    }

    private ApprovalDTO aMail(String subject, String replyTo) {
        return approvals.queueMail(user, List.of("ana@example.com", " ana@example.com "), subject,
                "  Thursday at 15:00 works.  ", replyTo, "Ana asked", ApprovalOrigin.CHAT, null).approval();
    }

    private List<NewEvent> eventsAdded(String title) {
        return google.insertedEvents().stream().filter(event -> event.title().equals(title)).toList();
    }

    private List<OutgoingMail> mailSent(String subject) {
        return google.sentMail().stream().filter(mail -> mail.subject().equals(subject)).toList();
    }

    // ---- a proposal waits ----

    @Test
    @DisplayName("queueing does nothing at Google: the proposal waits with everything the card shows")
    void queueingOnlyWaits() {
        connect(user, ACT, ACT);
        String title = "Dentist " + tag;

        ApprovalDTO queued = anEvent(user, title);

        assertThat(queued.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(queued.kind()).isEqualTo(ApprovalKind.GOOGLE_CALENDAR_EVENT);
        assertThat(queued.title()).isEqualTo(title);
        assertThat(queued.reason()).isEqualTo("You mentioned it");
        assertThat(queued.detail()).containsEntry("date", TOMORROW.toString())
                .containsEntry("start", "18:00").containsEntry("end", "19:00")
                .containsEntry("location", "Main street 12");
        assertThat(queued.decidedAt()).isNull();
        assertThat(eventsAdded(title)).isEmpty();
        ApprovalsDTO all = approvals.list(user.getId());
        assertThat(all.pending()).extracting(ApprovalDTO::id).containsExactly(queued.id());
        assertThat(all.recent()).isEmpty();
        assertThat(approvals.pendingCount(user.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("the same proposal twice leaves one card")
    void theSameProposalTwice() {
        Queued first = approvals.queueTask(user, "Buy a gift " + tag, TOMORROW, null, null, null,
                ApprovalOrigin.PASS, null);
        Queued second = approvals.queueTask(user, "Buy a gift " + tag, TOMORROW, null, null, "another reason",
                ApprovalOrigin.PASS, null);

        assertThat(first.alreadyWaiting()).isFalse();
        assertThat(second.alreadyWaiting()).isTrue();
        assertThat(second.approval().id()).isEqualTo(first.approval().id());
        assertThat(count("agent_approvals", user)).isEqualTo(1);
    }

    @Test
    @DisplayName("twenty proposals may wait and the twenty-first is refused")
    void theQueueHasALimit() {
        for (int i = 0; i < 20; i++) {
            approvals.queueTask(user, "Task " + i + " " + tag, TOMORROW, null, null, null, ApprovalOrigin.PASS, null);
        }

        assertKey(() -> approvals.queueTask(user, "One more " + tag, TOMORROW, null, null, null,
                ApprovalOrigin.PASS, null), ErrorKey.APPROVAL_LIMIT_REACHED);
        assertThat(approvals.pendingCount(user.getId())).isEqualTo(20);
    }

    @Test
    @DisplayName("a proposal that makes no sense is refused with words the model can act on")
    void validation() {
        assertThatThrownBy(() -> approvals.queueEvent(user, "Past " + tag, LocalDate.now(ZoneOffset.UTC).minusDays(1),
                LocalTime.NOON, null, null, null, null, ApprovalOrigin.CHAT, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already passed");
        assertThatThrownBy(() -> approvals.queueEvent(user, "No start " + tag, TOMORROW, null, LocalTime.NOON, null,
                null, null, ApprovalOrigin.CHAT, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.queueEvent(user, " ", TOMORROW, null, null, null, null, null,
                ApprovalOrigin.CHAT, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.queueMail(user, List.of("Ana <ana@example.com>"), "Hi", "Body", null, null,
                ApprovalOrigin.CHAT, null)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("bare");
        assertThatThrownBy(() -> approvals.queueMail(user, List.of(), "Hi", "Body", null, null,
                ApprovalOrigin.CHAT, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.queueMail(user, List.of("ana@example.com"), "Hi", " ", null, null,
                ApprovalOrigin.CHAT, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.queueMail(user, List.of("ana@example.com"), "Hi", "Body", "../x", null,
                ApprovalOrigin.CHAT, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.queueTask(user, "Yesterday " + tag, LocalDate.now(ZoneOffset.UTC).minusDays(1),
                null, null, null, ApprovalOrigin.PASS, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(count("agent_approvals", user)).isZero();
    }

    // ---- yes ----

    @Test
    @DisplayName("approving an event adds it to Google Calendar once and keeps the link to it")
    void approvingAnEvent() {
        connect(user, ACT, OFF);
        String title = "Dentist " + tag;
        ApprovalDTO queued = anEvent(user, title);

        ApprovalDTO done = approvals.approve(user, queued.id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.decidedAt()).isNotNull();
        assertThat(done.errorKey()).isNull();
        assertThat(done.link()).startsWith("https://calendar.google.com/");
        assertThat(eventsAdded(title)).hasSize(1);
        NewEvent event = eventsAdded(title).get(0);
        assertThat(event.date()).isEqualTo(TOMORROW);
        assertThat(event.start()).isEqualTo(LocalTime.of(18, 0));
        assertThat(event.end()).isEqualTo(LocalTime.of(19, 0));
        assertThat(event.description()).isEqualTo("Check-up");
        ApprovalsDTO all = approvals.list(user.getId());
        assertThat(all.pending()).isEmpty();
        assertThat(all.recent()).extracting(ApprovalDTO::id).containsExactly(queued.id());
    }

    @Test
    @DisplayName("a second yes does not add the event again")
    void approvingTwice() {
        connect(user, ACT, OFF);
        String title = "Dentist " + tag;
        ApprovalDTO queued = anEvent(user, title);
        approvals.approve(user, queued.id());

        assertKey(() -> approvals.approve(user, queued.id()), ErrorKey.APPROVAL_CLOSED);
        assertKey(() -> approvals.reject(user.getId(), queued.id()), ErrorKey.APPROVAL_CLOSED);

        assertThat(eventsAdded(title)).hasSize(1);
    }

    @Test
    @DisplayName("approving a mail sends it from the person's account, to each address once, in its thread")
    void approvingAMail() {
        connect(user, OFF, ACT);
        String subject = "Thursday " + tag;
        ApprovalDTO queued = aMail(subject, "fakemail1");
        assertThat(mailSent(subject)).isEmpty();

        ApprovalDTO done = approvals.approve(user, queued.id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.link()).isNull();
        assertThat(mailSent(subject)).hasSize(1);
        OutgoingMail mail = mailSent(subject).get(0);
        assertThat(mail.to()).containsExactly("ana@example.com");
        assertThat(mail.body()).isEqualTo("Thursday at 15:00 works.");
        assertThat(mail.threadId()).isEqualTo("fakethread1");
        assertThat(mail.inReplyToHeader()).isEqualTo("<fakemail1@mail.example.com>");
    }

    @Test
    @DisplayName("a reply to a message that no longer exists still goes, as a conversation of its own")
    void aReplyToADeletedMessage() {
        connect(user, OFF, ACT);
        String subject = "Gone " + tag;
        ApprovalDTO queued = aMail(subject, "deleted123");

        assertThat(approvals.approve(user, queued.id()).status()).isEqualTo(ApprovalStatus.DONE);

        assertThat(mailSent(subject)).hasSize(1);
        assertThat(mailSent(subject).get(0).threadId()).isNull();
    }

    @Test
    @DisplayName("approving a task puts it on Beyou's own calendar and needs no Google at all")
    void approvingATask() {
        ApprovalDTO queued = approvals.queueTask(user, "Buy a gift " + tag, TOMORROW, LocalTime.of(9, 30),
                "Something small", "The birthday is on Saturday", ApprovalOrigin.PASS, null).approval();

        ApprovalDTO done = approvals.approve(user, queued.id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.link()).isEqualTo("/calendar?date=" + TOMORROW);
        assertThat(jdbc.queryForList("SELECT title FROM calendar_tasks WHERE user_id = ?", String.class, user.getId()))
                .containsExactly("Buy a gift " + tag);
    }

    // ---- yes, but it cannot run yet ----

    @Test
    @DisplayName("approved with nothing connected, the proposal keeps waiting and says why; once connected it runs")
    void approvingBeforeConnecting() {
        String title = "Dentist " + tag;
        ApprovalDTO queued = anEvent(user, title);

        ApprovalDTO held = approvals.approve(user, queued.id());

        assertThat(held.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(held.errorKey()).isEqualTo("CONNECTION_NOT_CONNECTED");
        assertThat(held.decidedAt()).isNull();
        assertThat(eventsAdded(title)).isEmpty();
        assertThat(approvals.pendingCount(user.getId())).isEqualTo(1);

        connect(user, ACT, OFF);
        ApprovalDTO done = approvals.approve(user, queued.id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.errorKey()).isNull();
        assertThat(eventsAdded(title)).hasSize(1);
    }

    @Test
    @DisplayName("approved while the app is read-only, nothing is sent and the proposal keeps waiting")
    void approvingAboveTheLevel() {
        connect(user, READ, READ);
        String subject = "Held " + tag;
        ApprovalDTO mail = aMail(subject, null);
        ApprovalDTO event = anEvent(user, "Held " + tag);

        assertThat(approvals.approve(user, mail.id()))
                .satisfies(held -> {
                    assertThat(held.status()).isEqualTo(ApprovalStatus.PENDING);
                    assertThat(held.errorKey()).isEqualTo("CONNECTION_CONSENT_NEEDED");
                });
        assertThat(approvals.approve(user, event.id()).errorKey()).isEqualTo("CONNECTION_CONSENT_NEEDED");

        assertThat(mailSent(subject)).isEmpty();
        assertThat(eventsAdded("Held " + tag)).isEmpty();
    }

    // ---- no ----

    @Test
    @DisplayName("a rejected proposal is closed for good and nothing happens")
    void rejecting() {
        connect(user, ACT, OFF);
        String title = "Dentist " + tag;
        ApprovalDTO queued = anEvent(user, title);

        ApprovalDTO rejected = approvals.reject(user.getId(), queued.id());

        assertThat(rejected.status()).isEqualTo(ApprovalStatus.REJECTED);
        assertThat(rejected.decidedAt()).isNotNull();
        assertKey(() -> approvals.approve(user, queued.id()), ErrorKey.APPROVAL_CLOSED);
        assertThat(eventsAdded(title)).isEmpty();
        assertThat(approvals.pendingCount(user.getId())).isZero();
    }

    // ---- whose, and until when ----

    @Test
    @DisplayName("somebody else's proposal reads as missing, for yes and for no")
    void anotherAccountsProposal() {
        User other = account("en");
        connect(other, ACT, OFF);
        String title = "Theirs " + tag;
        ApprovalDTO theirs = anEvent(other, title);

        assertKey(() -> approvals.approve(user, theirs.id()), ErrorKey.APPROVAL_NOT_FOUND);
        assertKey(() -> approvals.reject(user.getId(), theirs.id()), ErrorKey.APPROVAL_NOT_FOUND);
        assertKey(() -> approvals.approve(user, UUID.randomUUID()), ErrorKey.APPROVAL_NOT_FOUND);

        assertThat(approvals.list(other.getId()).pending()).hasSize(1);
        assertThat(eventsAdded(title)).isEmpty();
    }

    @Test
    @DisplayName("a proposal whose moment passed cannot be approved and leaves the waiting list")
    void expiry() {
        connect(user, ACT, OFF);
        String title = "Too late " + tag;
        ApprovalDTO queued = anEvent(user, title);
        jdbc.update("UPDATE agent_approvals SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), queued.id());

        assertKey(() -> approvals.approve(user, queued.id()), ErrorKey.APPROVAL_EXPIRED);

        assertThat(eventsAdded(title)).isEmpty();
        ApprovalsDTO all = approvals.list(user.getId());
        assertThat(all.pending()).isEmpty();
        assertThat(all.recent()).extracting(ApprovalDTO::status).containsExactly(ApprovalStatus.EXPIRED);
        assertThat(approvals.pendingCount(user.getId())).isZero();

        // The read above stored it as expired. An answer that arrives after that still hears
        // "too late", not "already answered", which nobody did.
        assertKey(() -> approvals.approve(user, queued.id()), ErrorKey.APPROVAL_EXPIRED);
        assertKey(() -> approvals.reject(user.getId(), queued.id()), ErrorKey.APPROVAL_EXPIRED);
    }

    @Test
    @DisplayName("recent and the 30-day clean-up count from when a proposal ended, not from when it was made")
    void anOldProposalAnsweredToday() {
        connect(user, ACT, OFF);
        String title = "Made long ago " + tag;
        ApprovalDTO queued = anEvent(user, title);
        // Proposed forty days back for an event still ahead, which a calendar allows.
        jdbc.update("UPDATE agent_approvals SET created_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(40))), queued.id());

        assertThat(approvals.approve(user, queued.id()).status()).isEqualTo(ApprovalStatus.DONE);

        // Answered a moment ago: it is recent, and the clean-up leaves it alone.
        assertThat(approvals.list(user.getId()).recent()).extracting(ApprovalDTO::id).containsExactly(queued.id());

        // Eight days after the answer it has left the recent list and is still kept.
        jdbc.update("UPDATE agent_approvals SET decided_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(8))), queued.id());
        assertThat(approvals.list(user.getId()).recent()).isEmpty();
        assertThat(count("agent_approvals", user)).isEqualTo(1);

        // Thirty-one days after the answer the next read deletes it.
        jdbc.update("UPDATE agent_approvals SET decided_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(31))), queued.id());
        approvals.list(user.getId());
        assertThat(count("agent_approvals", user)).isZero();
    }

    @Test
    @DisplayName("the export carries every proposal with its full text and its answer")
    void export() {
        ApprovalDTO queued = aMail("Exported " + tag, null);
        approvals.reject(user.getId(), queued.id());

        assertThat(approvals.exportForUser(user.getId())).hasSize(1).first()
                .satisfies(row -> {
                    assertThat(row.get("status").toString()).isEqualTo("REJECTED");
                    assertThat(row.toString()).contains("Thursday at 15:00 works.", "ana@example.com");
                });
    }
}
