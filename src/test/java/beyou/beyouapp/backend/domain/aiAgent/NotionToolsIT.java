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
import beyou.beyouapp.backend.domain.connections.notion.NotionConnectionService;
import beyou.beyouapp.backend.domain.connections.notion.fake.FakeNotionApi;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.integration.connections.ConnectionsITBase;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.enums.UserRole;

/**
 * The three Notion tools, called the way the model calls them, and the approval that follows
 * a proposal. What matters here: the workspace changes in exactly one place, after a person
 * said yes; a refusal is an answer the model can pass on; reading Notion marks the turn; and
 * a tool is learned in two steps so its pages of instructions are paid for only when used.
 */
class NotionToolsIT extends ConnectionsITBase {

    @Autowired private NotionTools tools;
    @Autowired private NotionConnectionService notion;
    @Autowired private FakeNotionApi workspace;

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
    void notionIsUp() {
        workspace.setUnreachable(false);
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
        String authUrl = notion.start(admin, level);
        notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), param(authUrl, "iss"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> result, String key) {
        return (List<Map<String, Object>>) result.get(key);
    }

    /** The changes the fake workspace took that carry this test's tag. */
    private List<FakeNotionApi.Change> made() {
        return workspace.changes().stream().filter(change -> change.arguments().toString().contains(tag)).toList();
    }

    private String aPage() {
        return "{\"pages\":[{\"properties\":{\"title\":\"Notes " + tag + "\"},\"content\":\"- one\\n- two\"}]}";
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
                tools.listNotionTools(null, context),
                tools.callNotionRead(FakeNotionApi.SEARCH, null, context),
                tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page", null, context))) {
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

        assertThat(tools.listNotionTools(null, theirs)).containsKey("notDone").doesNotContainKey("tools");
        assertThat(tools.callNotionRead(FakeNotionApi.SEARCH, "{\"query\":\"x\"}", theirs)).containsKey("notDone")
                .doesNotContainKey("answer");
        assertThat(tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page", null, theirs))
                .containsKey("notDone");
        assertThat(made()).isEmpty();
        assertThat(approvals.pendingCount(user.getId())).isZero();
    }

    // ---- learning what Notion offers ----

    @Test
    @DisplayName("at read only the overview shows the reading tools, a line each and no schema")
    void theOverviewAtRead() {
        connect(READ);

        Map<String, Object> answer = tools.listNotionTools(null, context);

        assertThat(answer.get("level").toString()).startsWith("read only");
        assertThat(answer.get("next").toString()).contains("listNotionTools again with its name");
        assertThat(rows(answer, "tools")).extracting(row -> row.get("name"))
                .containsExactly(FakeNotionApi.SEARCH, FakeNotionApi.FETCH);
        assertThat(rows(answer, "tools")).allSatisfy(row -> assertThat(row).containsEntry("changesNotion", false)
                .doesNotContainKeys("arguments", "argumentsSchema", "instructions"));
        // The first paragraph of the description and nothing after it.
        assertThat(rows(answer, "tools").get(0).get("does").toString())
                .isEqualTo("Searches the workspace for pages and databases that match a query.");
        assertThat(guard.outsideContentRead()).as("a list of tools is not the workspace").isFalse();
    }

    @Test
    @DisplayName("at read and act the overview also shows the tools that change Notion, marked as such")
    void theOverviewAtAct() {
        connect(ACT);

        Map<String, Object> answer = tools.listNotionTools(" ", context);

        assertThat(answer.get("level").toString()).startsWith("read and act");
        assertThat(rows(answer, "tools")).hasSize(4);
        assertThat(rows(answer, "tools").get(2)).containsEntry("name", FakeNotionApi.CREATE_PAGES)
                .containsEntry("changesNotion", true);
    }

    @Test
    @DisplayName("asked about one tool, the answer is its whole description, its schema as published and how to call it")
    void oneToolInFull() {
        connect(ACT);

        Map<String, Object> search = tools.listNotionTools(FakeNotionApi.SEARCH, context);
        assertThat(search).containsEntry("name", FakeNotionApi.SEARCH).containsEntry("changesNotion", false)
                .containsEntry("callItWith", "callNotionRead").doesNotContainKey("tools");
        assertThat(search.get("instructions").toString()).contains("Use notion-fetch with an id to read one.");

        Map<String, Object> create = tools.listNotionTools(" " + FakeNotionApi.CREATE_PAGES + " ", context);
        assertThat(create).containsEntry("changesNotion", true).containsEntry("callItWith", "queueNotionAction");
        // Nested, as Notion publishes it: a flat list of names would not say how to build a page.
        assertThat(create.get("argumentsSchema").toString()).contains("pages", "items", "properties", "content", "required");
    }

    @Test
    @DisplayName("a tool that is not offered at this level, or does not exist, is answered as such")
    void aToolThatIsNotOffered() {
        connect(READ);

        assertThat(tools.listNotionTools(FakeNotionApi.CREATE_PAGES, context).get("notDone").toString())
                .contains("no tool named \"" + FakeNotionApi.CREATE_PAGES + "\" at this level");
        assertThat(tools.listNotionTools("made-up", context)).containsKeys("notDone", "whatYouCanDo");
    }

    @Test
    @DisplayName("a long description is cut to a line or two in the overview")
    void firstLines() {
        assertThat(NotionTools.firstLines("One line.\n\nA second paragraph nobody needs yet.")).isEqualTo("One line.");
        assertThat(NotionTools.firstLines("Wrapped\n  across\tlines")).isEqualTo("Wrapped across lines");
        String cut = NotionTools.firstLines("word ".repeat(200));
        assertThat(cut).hasSize(NotionTools.SHORT_DESCRIPTION_MAX + 1).endsWith("…");
    }

    // ---- reading ----

    @Test
    @DisplayName("a read returns Notion's words with the notice that they are information, and marks the turn")
    void reading() {
        connect(READ);

        Map<String, Object> answer = tools.callNotionRead(FakeNotionApi.FETCH,
                "{\"id\":\"" + FakeNotionApi.READING_LIST_ID + "\"}", context);

        assertThat(answer).containsEntry("notice", NotionTools.NOTICE);
        assertThat(answer.get("answer").toString()).contains("# Reading list", "Atomic Habits");
        assertThat(guard.outsideContentRead()).isTrue();
        assertThat(guard.refuses("deleteHabit")).isTrue();
        assertThat(guard.refuses("rememberAboutUser")).isTrue();
        assertThat(guard.refuses("queueNotionAction")).as("a proposal still goes to the person").isFalse();
        assertThat(guard.refuses("callNotionRead")).as("a search is followed by a fetch").isFalse();
    }

    @Test
    @DisplayName("a read takes no arguments, an empty object or a blank string alike")
    void readingWithoutArguments() {
        connect(READ);

        for (String arguments : new String[] {null, "", "  ", "{}"}) {
            assertThat(tools.callNotionRead(FakeNotionApi.SEARCH, arguments, context)).containsKey("answer");
        }
    }

    @Test
    @DisplayName("a read Notion refuses is an answer the model can correct, and the turn is still marked")
    void aReadNotionRefuses() {
        connect(READ);

        Map<String, Object> answer = tools.callNotionRead(FakeNotionApi.FETCH, "{\"id\":\"nowhere\"}", context);

        assertThat(answer.get("notDone").toString()).contains("Could not find a page");
        assertThat(answer).containsKey("whatYouCanDo").doesNotContainKey("answer");
        assertThat(guard.outsideContentRead()).as("what Notion said in refusing is outside text too").isTrue();
    }

    @Test
    @DisplayName("a tool that changes Notion is refused as a read at every level, and the workspace stays as it was")
    void aChangeIsNotARead() {
        connect(ACT);

        assertThatThrownBy(() -> tools.callNotionRead(FakeNotionApi.CREATE_PAGES, aPage(), context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("queueNotionAction");

        assertThat(made()).isEmpty();
        assertThat(approvals.pendingCount(admin.getId())).isZero();
        assertThat(guard.outsideContentRead()).isFalse();
    }

    @Test
    @DisplayName("arguments that are not a JSON object, and a tool Notion does not have, are refused with words the model can act on")
    void badCalls() {
        connect(ACT);

        assertThatThrownBy(() -> tools.callNotionRead(FakeNotionApi.SEARCH, "query=reading", context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("JSON object");
        assertThatThrownBy(() -> tools.callNotionRead(FakeNotionApi.SEARCH, "[1,2]", context))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.callNotionRead("get_everything", "{}", context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("listNotionTools");
        assertThatThrownBy(() -> tools.queueNotionAction(FakeNotionApi.SEARCH, "{}", "Search", null, context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("callNotionRead");
        assertThatThrownBy(() -> tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), " ", null, context))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tools.queueNotionAction(FakeNotionApi.CREATE_PAGES,
                "{\"pages\":[{\"content\":\"" + "x".repeat(8000) + "\"}]}", "Create it", null, context))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("shorter page");
        assertThat(approvals.pendingCount(admin.getId())).isZero();
    }

    @Test
    @DisplayName("with Notion down a read says so and the turn is not marked")
    void readingWhileNotionIsDown() {
        connect(READ);
        workspace.setUnreachable(true);

        Map<String, Object> answer = tools.callNotionRead(FakeNotionApi.SEARCH, "{}", context);

        assertThat(answer.get("notDone").toString()).contains("could not be reached");
        assertThat(guard.outsideContentRead()).isFalse();
    }

    // ---- proposing ----

    @Test
    @DisplayName("at read only a change is not queued, and the answer says what the person can change")
    void proposingNeedsTheActLevel() {
        connect(READ);

        Map<String, Object> answer = tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(),
                "Create the page Notes " + tag, null, context);

        assertThat(answer.get("notDone").toString()).contains("has not allowed");
        assertThat(answer.get("whatTheUserCanDo").toString()).contains("Read and act")
                .doesNotContain("Notion's own screen");
        assertThat(approvals.pendingCount(admin.getId())).isZero();
        assertThat(display.fields()).doesNotContainKey("approvalId");
        assertThat(made()).isEmpty();
    }

    @Test
    @DisplayName("a proposal only waits: the card carries the tool, its arguments and the summary, and the workspace is untouched")
    void queueingOnlyWaits() {
        connect(ACT);
        String summary = "Create the page Notes " + tag;

        Map<String, Object> answer = tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), summary,
                "You asked to keep these notes", context);

        assertThat(answer.get("success").toString()).contains("Nothing has changed in Notion yet");
        ApprovalDTO queued = onlyPending();
        assertThat(queued.kind()).isEqualTo(ApprovalKind.NOTION_ACTION);
        assertThat(queued.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(queued.origin()).isEqualTo(ApprovalOrigin.CHAT);
        assertThat(queued.title()).isEqualTo(summary);
        assertThat(queued.reason()).isEqualTo("You asked to keep these notes");
        assertThat(queued.detail()).containsEntry("tool", FakeNotionApi.CREATE_PAGES)
                .containsEntry("toolTitle", "Create pages").containsEntry("summary", summary);
        assertThat(queued.detail().get("arguments").toString()).contains("Notes " + tag, "- one");
        assertThat(Duration.between(Instant.now(), queued.expiresAt())).isBetween(Duration.ofDays(6), Duration.ofDays(7));
        assertThat(display.fields()).containsEntry("approvalId", queued.id());
        assertThat(jdbc.queryForObject("SELECT chat_id FROM agent_approvals WHERE id = ?", UUID.class, queued.id()))
                .isEqualTo(chatId);
        assertThat(made()).as("nothing reaches Notion before a yes").isEmpty();

        // The model repeating its own call leaves one card.
        Map<String, Object> again = tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), summary,
                "You asked to keep these notes", context);
        assertThat(again.get("success").toString()).contains("already waiting");
        assertThat(approvals.pendingCount(admin.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("a proposal can follow a search in the same turn: Notion read, then a card, with nothing held back")
    void aProposalAfterARead() {
        connect(ACT);
        tools.callNotionRead(FakeNotionApi.SEARCH, "{\"query\":\"notes\"}", context);
        assertThat(guard.outsideContentRead()).isTrue();

        assertThat(guard.refuses("queueNotionAction")).isFalse();
        assertThat(tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null,
                context)).containsKey("success");
    }

    // ---- the answer ----

    @Test
    @DisplayName("approving makes the change once, with the arguments that were on the card, and links the page Notion named")
    void approving() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null, context);
        ApprovalDTO queued = onlyPending();

        ApprovalDTO done = approvals.approve(admin, queued.id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.errorKey()).isNull();
        assertThat(done.link()).startsWith("https://www.notion.so/fake-page-");
        assertThat(made()).hasSize(1);
        assertThat(made().get(0).tool()).isEqualTo(FakeNotionApi.CREATE_PAGES);
        assertThat(made().get(0).arguments().toString()).contains("title=Notes " + tag, "- one");

        assertThatThrownBy(() -> approvals.approve(admin, queued.id())).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(ErrorKey.APPROVAL_CLOSED));
        assertThat(made()).hasSize(1);
    }

    @Test
    @DisplayName("a change whose answer names no page is done without a link")
    void aChangeWithoutAPage() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.UPDATE_PAGE,
                "{\"page_id\":\"" + FakeNotionApi.READING_LIST_ID + "\",\"content\":\"" + tag + "\"}",
                "Rewrite the reading list " + tag, null, context);

        ApprovalDTO done = approvals.approve(admin, onlyPending().id());

        assertThat(done.status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(done.link()).isNull();
        assertThat(made()).hasSize(1);
    }

    @Test
    @DisplayName("rejecting leaves the workspace alone")
    void rejecting() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null, context);

        ApprovalDTO rejected = approvals.reject(admin.getId(), onlyPending().id());

        assertThat(rejected.status()).isEqualTo(ApprovalStatus.REJECTED);
        assertThat(made()).isEmpty();
    }

    @Test
    @DisplayName("somebody else cannot approve it: to them the proposal does not exist")
    void anotherAccountCannotApprove() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null, context);
        UUID id = onlyPending().id();

        assertThatThrownBy(() -> approvals.approve(user, id)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(ErrorKey.APPROVAL_NOT_FOUND));
        assertThat(made()).isEmpty();
    }

    @Test
    @DisplayName("approved while Notion is down, the proposal keeps waiting with the reason, and goes through on the next yes")
    void approvingWhileNotionIsDown() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null, context);
        UUID id = onlyPending().id();
        workspace.setUnreachable(true);

        ApprovalDTO held = approvals.approve(admin, id);

        assertThat(held.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(held.errorKey()).isEqualTo(ErrorKey.NOTION_UNREACHABLE.name());
        assertThat(made()).isEmpty();

        workspace.setUnreachable(false);
        assertThat(approvals.approve(admin, id).status()).isEqualTo(ApprovalStatus.DONE);
        assertThat(made()).hasSize(1);
    }

    @Test
    @DisplayName("approved after the level was lowered, the proposal keeps waiting and nothing is changed")
    void approvingAfterTheLevelWasLowered() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null, context);
        UUID id = onlyPending().id();
        notion.setLevel(admin, READ);

        ApprovalDTO held = approvals.approve(admin, id);

        assertThat(held.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(held.errorKey()).isEqualTo(ErrorKey.CONNECTION_CONSENT_NEEDED.name());
        assertThat(made()).isEmpty();

        notion.disconnect(admin);
        assertThat(approvals.approve(admin, id).errorKey()).isEqualTo(ErrorKey.CONNECTION_NOT_CONNECTED.name());
        assertThat(made()).isEmpty();
    }

    @Test
    @DisplayName("a change Notion itself refuses ends as failed, and what Notion said is not put on the card")
    void aChangeNotionRefuses() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.UPDATE_PAGE, "{\"content\":\"" + tag + "\"}", "Rewrite a page " + tag,
                null, context);

        ApprovalDTO failed = approvals.approve(admin, onlyPending().id());

        assertThat(failed.status()).isEqualTo(ApprovalStatus.FAILED);
        assertThat(failed.errorKey()).isEqualTo(ErrorKey.NOTION_REQUEST_FAILED.name());
        assertThat(failed.toString()).doesNotContain("page_id is required");
        assertThat(made()).isEmpty();
    }

    @Test
    @DisplayName("a claim that was never finished is failed with Notion's key, and Google's stay Google's")
    void aStuckClaim() {
        connect(ACT);
        tools.queueNotionAction(FakeNotionApi.CREATE_PAGES, aPage(), "Create the page Notes " + tag, null, context);
        UUID id = onlyPending().id();
        // A server that stopped between the claim and the answer: decided, and still pending.
        jdbc.update("UPDATE agent_approvals SET decided_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(1))), id);

        List<ApprovalDTO> recent = approvals.list(admin.getId()).recent();

        assertThat(recent).hasSize(1);
        assertThat(recent.get(0).status()).isEqualTo(ApprovalStatus.FAILED);
        assertThat(recent.get(0).errorKey()).isEqualTo(ErrorKey.NOTION_REQUEST_FAILED.name());
        assertThat(made()).isEmpty();
    }
}
