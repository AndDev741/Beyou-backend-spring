package beyou.beyouapp.backend.domain.aiAgent;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalKind;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalStatus;
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import beyou.beyouapp.backend.domain.connections.befree.fake.FakeBefreeApi;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.integration.connections.ConnectionsITBase;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.enums.UserRole;

/**
 * The three beFree tools, called the way the model calls them, and the approval that follows
 * a proposal. What matters here: the ledger changes in exactly one place, after a person said
 * yes; a refusal is an answer the model can pass on; and reading the ledger marks the turn.
 */
class BefreeToolsIT extends ConnectionsITBase {

    @Autowired private BefreeTools tools;
    @Autowired private BefreeConnectionService befree;
    @Autowired private FakeBefreeApi ledger;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);
    private User admin;
    private OutsideContentGuard guard;
    private ToolDisplay display;
    private ToolContext context;
    private UUID chatId;

    @BeforeEach
    void aTurn() {
        admin = account("en");
        admin.setUserRole(UserRole.ADMIN);
        admin = userRepository.saveAndFlush(admin);
        context = turnOf(admin);
    }

    @AfterEach
    void befreeIsUp() {
        ledger.setUnreachable(false);
    }

    private ToolContext turnOf(User account) {
        guard = new OutsideContentGuard();
        display = new ToolDisplay();
        chatId = UUID.randomUUID();
        Map<String, Object> values = new HashMap<>();
        values.put("userId", account.getId());
        values.put("chatId", chatId);
        values.put(OutsideContentGuard.KEY, guard);
        values.put(ToolDisplay.KEY, display);
        return new ToolContext(values);
    }

    private void connect(ConnectionLevel level) {
        String authUrl = befree.start(admin, level);
        befree.complete(admin, param(authUrl, "code"), param(authUrl, "state"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> result, String key) {
        return (List<Map<String, Object>>) result.get(key);
    }

    private List<FakeBefreeApi.Change> recorded() {
        return ledger.ledger().stream()
                .filter(change -> String.valueOf(change.arguments().get("description")).contains(tag)).toList();
    }

    private String lunch() {
        return "{\"amount\":-12.5,\"description\":\"Lunch " + tag + "\",\"category\":\"Food\"}";
    }

    private ApprovalDTO onlyPending() {
        List<ApprovalDTO> pending = approvals.list(admin.getId()).pending();
        assertThat(pending).hasSize(1);
        return pending.get(0);
    }

    // ---- who has the tools ----

    @Test
    @DisplayName("with nothing connected every tool says so and tells the person where to connect")
    void nothingConnected() {
        for (Map<String, Object> answer : List.of(
                tools.listBefreeTools(context),
                tools.callBefreeRead(FakeBefreeApi.MONTH_SUMMARY, null, context),
                tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch", null, context))) {
            assertThat(answer).containsKeys("notDone", "whatTheUserCanDo").doesNotContainKeys("notice", "answer");
            assertThat(answer.get("whatTheUserCanDo").toString())
                    .contains("[Connected apps](/second-brain)").doesNotContain("/assistant");
        }
        assertThat(guard.outsideContentRead()).isFalse();
        assertThat(approvals.pendingCount(admin.getId())).isZero();
    }

    @Test
    @DisplayName("an ordinary account gets the same refusal from every tool, even if a model called one by name")
    void anOrdinaryAccount() {
        ToolContext theirs = turnOf(user);

        assertThat(tools.listBefreeTools(theirs)).containsKey("notDone").doesNotContainKey("tools");
        assertThat(tools.callBefreeRead(FakeBefreeApi.MONTH_SUMMARY, "{}", theirs)).containsKey("notDone")
                .doesNotContainKey("answer");
        assertThat(tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch", null, theirs))
                .containsKey("notDone");
        assertThat(recorded()).isEmpty();
        assertThat(approvals.pendingCount(user.getId())).isZero();
    }

    // ---- reading ----

    @Test
    @DisplayName("at read only the list shows the reading tools with their arguments spelled out")
    void listingAtRead() {
        connect(READ);

        Map<String, Object> answer = tools.listBefreeTools(context);

        assertThat(answer.get("level").toString()).startsWith("read only");
        assertThat(rows(answer, "tools")).extracting(row -> row.get("name"))
                .containsExactly(FakeBefreeApi.MONTH_SUMMARY, FakeBefreeApi.LIST_TRANSACTIONS);
        assertThat(rows(answer, "tools")).allSatisfy(row -> assertThat(row).containsEntry("changesTheLedger", false));
        assertThat(rows(answer, "tools").get(0).get("arguments").toString())
                .contains("month=string, optional: The month as yyyy-MM");
        assertThat(guard.outsideContentRead()).as("a list of tools is not the ledger").isFalse();
    }

    @Test
    @DisplayName("at read and act the list also shows the tools that change the ledger, marked as such")
    void listingAtAct() {
        connect(ACT);

        Map<String, Object> answer = tools.listBefreeTools(context);

        assertThat(answer.get("level").toString()).startsWith("read and act");
        assertThat(rows(answer, "tools")).hasSize(4);
        Map<String, Object> add = rows(answer, "tools").get(2);
        assertThat(add).containsEntry("name", FakeBefreeApi.ADD_TRANSACTION).containsEntry("changesTheLedger", true);
        assertThat(add.get("arguments").toString()).contains("amount=number, required", "category=string, optional");
    }

    @Test
    @DisplayName("a read returns the ledger's words with the notice that they are information, and marks the turn")
    void reading() {
        connect(READ);

        Map<String, Object> answer = tools.callBefreeRead(FakeBefreeApi.MONTH_SUMMARY, "{\"month\":\"2026-11\"}", context);

        assertThat(answer).containsEntry("notice", BefreeTools.NOTICE);
        assertThat(answer.get("answer").toString()).contains("Month 2026-11", "spent 1840.50 EUR");
        assertThat(guard.outsideContentRead()).isTrue();
        assertThat(guard.refuses("deleteHabit")).isTrue();
        assertThat(guard.refuses("queueBefreeAction")).as("a proposal still goes to the person").isFalse();
    }

    @Test
    @DisplayName("a read takes no arguments, an empty object or a blank string alike")
    void readingWithoutArguments() {
        connect(READ);

        for (String arguments : new String[] {null, "", "  ", "{}"}) {
            assertThat(tools.callBefreeRead(FakeBefreeApi.LIST_TRANSACTIONS, arguments, context))
                    .containsKey("answer");
        }
    }

    @Test
    @DisplayName("a tool that changes the ledger is refused as a read at every level, and the ledger stays as it was")
    void aChangeIsNotARead() {
        connect(ACT);

        assertThatThrownBy(() -> tools.callBefreeRead(FakeBefreeApi.ADD_TRANSACTION, lunch(), context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("queueBefreeAction");

        assertThat(recorded()).isEmpty();
        assertThat(approvals.pendingCount(admin.getId())).isZero();
        assertThat(guard.outsideContentRead()).isFalse();
    }

    @Test
    @DisplayName("arguments that are not a JSON object, and a tool beFree does not have, are refused with words the model can act on")
    void badCalls() {
        connect(ACT);

        assertThatThrownBy(() -> tools.callBefreeRead(FakeBefreeApi.MONTH_SUMMARY, "month=2026-11", context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("JSON object");
        assertThatThrownBy(() -> tools.callBefreeRead(FakeBefreeApi.MONTH_SUMMARY, "[1,2]", context))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.callBefreeRead("get_everything", "{}", context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("listBefreeTools");
        assertThatThrownBy(() -> tools.queueBefreeAction(FakeBefreeApi.MONTH_SUMMARY, "{}", "Read the month", null,
                context)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("callBefreeRead");
        assertThatThrownBy(() -> tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), " ", null, context))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION,
                "{\"amount\":-1,\"description\":\"" + "x".repeat(4000) + "\"}", "Record it", null, context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one change at a time");
        assertThat(approvals.pendingCount(admin.getId())).isZero();
    }

    @Test
    @DisplayName("with beFree down a read says so and the turn is not marked")
    void readingWhileBefreeIsDown() {
        connect(READ);
        ledger.setUnreachable(true);

        Map<String, Object> answer = tools.callBefreeRead(FakeBefreeApi.MONTH_SUMMARY, "{}", context);

        assertThat(answer.get("notDone").toString()).contains("could not be reached");
        assertThat(guard.outsideContentRead()).isFalse();
    }

    // ---- proposing ----

    @Test
    @DisplayName("at read only a change is not queued, and the answer says what the person can change")
    void proposingNeedsTheActLevel() {
        connect(READ);

        Map<String, Object> answer = tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(),
                "Record lunch " + tag + ": 12.50 EUR", null, context);

        assertThat(answer.get("notDone").toString()).contains("has not allowed");
        assertThat(answer.get("whatTheUserCanDo").toString()).contains("Read and act");
        assertThat(approvals.pendingCount(admin.getId())).isZero();
        assertThat(display.fields()).doesNotContainKey("approvalId");
        assertThat(recorded()).isEmpty();
    }

    @Test
    @DisplayName("a proposal only waits: the card carries the tool, its arguments and the summary, and the ledger is untouched")
    void queueingOnlyWaits() {
        connect(ACT);
        String summary = "Record lunch " + tag + ": 12.50 EUR";

        Map<String, Object> answer = tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), summary,
                "You said you paid for lunch", context);

        assertThat(answer.get("success").toString()).contains("Nothing has changed in beFree yet");
        ApprovalDTO queued = onlyPending();
        assertThat(queued.kind()).isEqualTo(ApprovalKind.BEFREE_ACTION);
        assertThat(queued.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(queued.origin()).isEqualTo(ApprovalOrigin.CHAT);
        assertThat(queued.title()).isEqualTo(summary);
        assertThat(queued.reason()).isEqualTo("You said you paid for lunch");
        assertThat(queued.detail()).containsEntry("tool", FakeBefreeApi.ADD_TRANSACTION)
                .containsEntry("toolTitle", "Add a transaction").containsEntry("summary", summary);
        assertThat(queued.detail().get("arguments").toString()).contains("amount=-12.5", "Lunch " + tag, "category=Food");
        assertThat(Duration.between(Instant.now(), queued.expiresAt())).isBetween(Duration.ofDays(6), Duration.ofDays(7));
        assertThat(display.fields()).containsEntry("approvalId", queued.id());
        assertThat(jdbc.queryForObject("SELECT chat_id FROM agent_approvals WHERE id = ?", UUID.class, queued.id()))
                .isEqualTo(chatId);
        assertThat(recorded()).as("nothing reaches the ledger before a yes").isEmpty();

        // The model repeating its own call leaves one card.
        Map<String, Object> again = tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), summary,
                "You said you paid for lunch", context);
        assertThat(again.get("success").toString()).contains("already waiting");
        assertThat(approvals.pendingCount(admin.getId())).isEqualTo(1);
    }

    // ---- the answer ----

    @Test
    @DisplayName("approving makes the change once, with the arguments that were on the card")
    void approving() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch " + tag, null, context);
        ApprovalDTO queued = onlyPending();

        ApprovalDTO done = approvals.approve(admin, queued.id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.errorKey()).isNull();
        assertThat(recorded()).hasSize(1);
        assertThat(recorded().get(0).tool()).isEqualTo(FakeBefreeApi.ADD_TRANSACTION);
        assertThat(recorded().get(0).arguments()).containsEntry("amount", -12.5)
                .containsEntry("description", "Lunch " + tag).containsEntry("category", "Food");

        assertThatThrownBy(() -> approvals.approve(admin, queued.id())).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(ErrorKey.APPROVAL_CLOSED));
        assertThat(recorded()).hasSize(1);
    }

    @Test
    @DisplayName("rejecting leaves the ledger alone")
    void rejecting() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch " + tag, null, context);

        ApprovalDTO rejected = approvals.reject(admin.getId(), onlyPending().id());

        assertThat(rejected.status()).isEqualTo(ApprovalStatus.REJECTED);
        assertThat(recorded()).isEmpty();
    }

    @Test
    @DisplayName("somebody else cannot approve it: to them the proposal does not exist")
    void anotherAccountCannotApprove() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch " + tag, null, context);
        UUID id = onlyPending().id();

        assertThatThrownBy(() -> approvals.approve(user, id)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(ErrorKey.APPROVAL_NOT_FOUND));
        assertThat(recorded()).isEmpty();
    }

    @Test
    @DisplayName("approved while beFree is down, the proposal keeps waiting with the reason, and goes through on the next yes")
    void approvingWhileBefreeIsDown() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch " + tag, null, context);
        UUID id = onlyPending().id();
        ledger.setUnreachable(true);

        ApprovalDTO held = approvals.approve(admin, id);

        assertThat(held.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(held.errorKey()).isEqualTo(ErrorKey.BEFREE_UNREACHABLE.name());
        assertThat(recorded()).isEmpty();

        ledger.setUnreachable(false);
        assertThat(approvals.approve(admin, id).status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(recorded()).hasSize(1);
    }

    @Test
    @DisplayName("approved after the level was lowered, the proposal keeps waiting and nothing is changed")
    void approvingAfterTheLevelWasLowered() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch " + tag, null, context);
        UUID id = onlyPending().id();
        befree.setLevel(admin, READ);

        ApprovalDTO held = approvals.approve(admin, id);

        assertThat(held.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(held.errorKey()).isEqualTo(ErrorKey.CONNECTION_CONSENT_NEEDED.name());
        assertThat(recorded()).isEmpty();

        befree.disconnect(admin);
        assertThat(approvals.approve(admin, id).errorKey()).isEqualTo(ErrorKey.CONNECTION_NOT_CONNECTED.name());
        assertThat(recorded()).isEmpty();
    }

    @Test
    @DisplayName("a change the ledger itself refuses ends as failed, and what the ledger said is not put on the card")
    void aChangeTheLedgerRefuses() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.SET_BUDGET, "{\"category\":\"Food " + tag + "\"}", "Set the food budget " + tag,
                null, context);

        ApprovalDTO failed = approvals.approve(admin, onlyPending().id());

        assertThat(failed.status()).isEqualTo(ApprovalStatus.FAILED);
        assertThat(failed.errorKey()).isEqualTo(ErrorKey.BEFREE_REQUEST_FAILED.name());
        assertThat(failed.toString()).doesNotContain("amount is required");
        assertThat(ledger.ledger()).noneMatch(change -> String.valueOf(change.arguments().get("category")).contains(tag));
    }

    @Test
    @DisplayName("a claim that was never finished is failed with beFree's key, and Google's stay Google's")
    void aStuckClaim() {
        connect(ACT);
        tools.queueBefreeAction(FakeBefreeApi.ADD_TRANSACTION, lunch(), "Record lunch " + tag, null, context);
        UUID id = onlyPending().id();
        // A server that stopped between the claim and the answer: decided, and still pending.
        jdbc.update("UPDATE agent_approvals SET decided_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(1))), id);

        List<ApprovalDTO> recent = approvals.list(admin.getId()).recent();

        assertThat(recent).hasSize(1);
        assertThat(recent.get(0).status()).isEqualTo(ApprovalStatus.FAILED);
        assertThat(recent.get(0).errorKey()).isEqualTo(ErrorKey.BEFREE_REQUEST_FAILED.name());
        assertThat(recorded()).isEmpty();
    }
}
