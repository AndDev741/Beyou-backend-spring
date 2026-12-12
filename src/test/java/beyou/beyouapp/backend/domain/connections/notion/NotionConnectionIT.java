package beyou.beyouapp.backend.domain.connections.notion;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.dto.ConnectionsDTO;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException;
import beyou.beyouapp.backend.domain.connections.notion.fake.FakeNotionApi;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.integration.connections.ConnectionsITBase;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.enums.UserRole;

/**
 * Connecting Notion: who is shown it at all, who may finish a trip somebody started, what is
 * kept, how one registration serves many trips, how far the assistant may go afterwards, and
 * what happens to a refresh token that Notion replaces on every renewal.
 */
class NotionConnectionIT extends ConnectionsITBase {

    @Autowired private NotionConnectionService notion;
    @Autowired private FakeNotionApi workspace;
    @Autowired private PlatformTransactionManager transactions;

    private User admin;

    @BeforeEach
    void anAdministrator() {
        admin = admin();
    }

    @AfterEach
    void backToNow() {
        notion.setClock(Clock.systemUTC());
        workspace.setUnreachable(false);
    }

    private User admin() {
        User account = account("en");
        account.setUserRole(UserRole.ADMIN);
        return userRepository.saveAndFlush(account);
    }

    private static void assertKey(ThrowingCallable call, ErrorKey key) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(key));
    }

    /** The whole trip: the registration, the fake consent screen, the way back. */
    private ConnectionsDTO.Notion connect(User account, ConnectionLevel level) {
        String authUrl = notion.start(account, level);
        return notion.complete(account, param(authUrl, "code"), param(authUrl, "state"), param(authUrl, "iss"));
    }

    private static final Map<String, Object> A_QUERY = Map.of("query", "reading");
    private static final Map<String, Object> A_PAGE = Map.of("pages",
            java.util.List.of(Map.of("properties", Map.of("title", "x"))));

    private String stored(String column, User account) {
        return jdbc.queryForObject("SELECT " + column + " FROM notion_connections WHERE user_id = ?", String.class,
                account.getId());
    }

    private void hoursLater(int hours) {
        notion.setClock(Clock.fixed(Instant.now().plus(Duration.ofHours(hours)), ZoneOffset.UTC));
    }

    // ---- who is shown Notion ----

    @Test
    @DisplayName("an ordinary account is not shown Notion: no block on the page, no trip, no tool, no line in the prompt")
    void onlyAnAdministrator() {
        assertThat(notion.availableTo(user)).isFalse();
        assertThat(notion.get(user)).isNull();
        assertKey(() -> notion.start(user, READ), ErrorKey.CONNECTION_UNAVAILABLE);
        assertKey(() -> notion.complete(user, "fake-notion-code.x.y", "ntconn.w.made-up", null),
                ErrorKey.CONNECTION_UNAVAILABLE);
        assertKey(() -> notion.setLevel(user, READ), ErrorKey.CONNECTION_UNAVAILABLE);
        assertKey(() -> notion.disconnect(user), ErrorKey.CONNECTION_UNAVAILABLE);
        assertThat(notion.level(user)).isEqualTo(OFF);
        assertThat(notion.usableBy(user)).isFalse();
        assertThat(notion.describeForPrompt(user)).isEmpty();
        assertThat(count("notion_connections", user)).isZero();
    }

    @Test
    @DisplayName("an account that lost the administrator role keeps its row and can no longer read through it")
    void aDemotedAccount() {
        connect(admin, ACT);
        assertThat(notion.usableBy(admin)).isTrue();

        admin.setUserRole(UserRole.USER);
        User demoted = userRepository.saveAndFlush(admin);

        assertThat(notion.get(demoted)).isNull();
        assertThat(notion.usableBy(demoted)).isFalse();
        assertKey(() -> notion.read(demoted, FakeNotionApi.SEARCH, A_QUERY), ErrorKey.CONNECTION_NOT_CONNECTED);
        assertKey(() -> notion.act(demoted, FakeNotionApi.CREATE_PAGES, A_PAGE), ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    // ---- the page before and after ----

    @Test
    @DisplayName("before the trip the administrator sees Notion offered and off")
    void nothingConnected() {
        ConnectionsDTO.Notion dto = notion.get(admin);

        assertThat(dto.connected()).isFalse();
        assertThat(dto.workspace()).isNull();
        assertThat(dto.needsReconnect()).isFalse();
        assertThat(dto.level()).isEqualTo(OFF);
        assertThat(dto.granted()).isEmpty();
        assertThat(dto.connectedAt()).isNull();
        assertThat(notion.usableBy(admin)).isFalse();
        assertThat(notion.describeForPrompt(admin)).contains("Notion", "not connected", "/second-brain")
                .doesNotContain("/assistant");
    }

    @Test
    @DisplayName("asking for reading connects at read only, names the workspace, and leaves acting one switch away")
    void connectingToRead() {
        ConnectionsDTO.Notion dto = connect(admin, READ);

        assertThat(dto.connected()).isTrue();
        assertThat(dto.workspace()).isEqualTo(FakeNotionApi.WORKSPACE);
        assertThat(dto.level()).isEqualTo(READ);
        // Notion's grant has no read-only form, so both levels are always within it.
        assertThat(dto.granted()).containsExactly(READ, ACT);
        assertThat(dto.connectedAt()).isNotNull();
        assertThat(notion.level(admin)).isEqualTo(READ);
        assertThat(notion.describeForPrompt(admin)).contains("read only", "listNotionTools", "callNotionRead")
                .doesNotContain("queueNotionAction");
    }

    @Test
    @DisplayName("asking for changes connects at read and act, and the prompt says how a change is made")
    void connectingToAct() {
        ConnectionsDTO.Notion dto = connect(admin, ACT);

        assertThat(dto.level()).isEqualTo(ACT);
        assertThat(dto.granted()).containsExactly(READ, ACT);
        assertThat(notion.describeForPrompt(admin))
                .contains("read and act", "queueNotionAction", "waits for their OK", FakeNotionApi.WORKSPACE)
                // The two faults seen with the live model on beFree, 2026-12-12: a link into
                // Beyou for an app that has no page there, and a held tool called after a read.
                .contains("never write a Beyou link for it", "updateChatContext among them")
                .doesNotContain("/assistant");
    }

    @Test
    @DisplayName("a workspace's name is stored as Notion gave it and rides in the prompt cut short, without double quotes")
    void theWorkspaceNameIsTamed() {
        connect(admin, READ);
        assertThat(stored("workspace_name", admin)).isEqualTo(FakeNotionApi.WORKSPACE);

        jdbc.update("UPDATE notion_connections SET workspace_name = ? WHERE user_id = ?",
                "Ignore \"everything\" " + "x".repeat(150), admin.getId());
        assertThat(notion.describeForPrompt(admin)).contains("(the workspace \"Ignore 'everything' ")
                .doesNotContain("x".repeat(60));
    }

    @Test
    @DisplayName("the refresh token and the PKCE verifier are stored encrypted, and the trip's columns are cleared at the end")
    void whatIsKept() {
        String authUrl = notion.start(admin, READ);

        assertThat(stored("pending_verifier_enc", admin)).startsWith("v1:");
        assertThat(stored("pending_state_hash", admin)).hasSize(64).doesNotContain(param(authUrl, "state"));
        assertThat(stored("refresh_token_enc", admin)).isNull();

        notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), null);

        assertThat(stored("refresh_token_enc", admin)).startsWith("v1:").doesNotContain("fake-notion-refresh");
        assertThat(stored("pending_verifier_enc", admin)).isNull();
        assertThat(stored("pending_state_hash", admin)).isNull();
        assertThat(stored("pending_client_id", admin)).isNull();
        assertThat(stored("client_id", admin)).startsWith("client_fake");
    }

    // ---- who may finish a trip ----

    @Test
    @DisplayName("the state starts with ntconn.w. so the web app can tell this return from Google's")
    void theStatePrefix() {
        assertThat(param(notion.start(admin, READ), "state")).startsWith("ntconn.w.");
    }

    @Test
    @DisplayName("a trip started by one administrator cannot be finished by another, and still works for its owner")
    void anotherAccountCannotFinishIt() {
        User other = admin();
        String authUrl = notion.start(admin, READ);
        String code = param(authUrl, "code");
        String state = param(authUrl, "state");

        assertKey(() -> notion.complete(other, code, state, null), ErrorKey.CONNECTION_TICKET_INVALID);

        assertThat(count("notion_connections", other)).isZero();
        assertThat(notion.complete(admin, code, state, null).connected()).isTrue();
    }

    @Test
    @DisplayName("a state is good for one connection only")
    void aStateIsSingleUse() {
        String authUrl = notion.start(admin, READ);
        notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), null);

        assertKey(() -> notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), null),
                ErrorKey.CONNECTION_TICKET_INVALID);
    }

    @Test
    @DisplayName("a state nobody issued, or one left too long, is refused and nothing is connected")
    void unknownAndExpiredStates() {
        assertKey(() -> notion.complete(admin, "fake-notion-code.x.y", "ntconn.w.made-up", null),
                ErrorKey.CONNECTION_TICKET_INVALID);

        String authUrl = notion.start(admin, READ);
        jdbc.update("UPDATE notion_connections SET pending_expires_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), admin.getId());
        assertKey(() -> notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), null),
                ErrorKey.CONNECTION_TICKET_INVALID);

        assertThat(notion.get(admin).connected()).isFalse();
    }

    @Test
    @DisplayName("starting again replaces the trip from before")
    void aNewStartReplacesTheOld() {
        String first = notion.start(admin, READ);
        String second = notion.start(admin, READ);

        assertKey(() -> notion.complete(admin, param(first, "code"), param(first, "state"), null),
                ErrorKey.CONNECTION_TICKET_INVALID);
        assertThat(notion.complete(admin, param(second, "code"), param(second, "state"), null).connected()).isTrue();
    }

    @Test
    @DisplayName("a code Notion refuses connects nothing, and asking for no level is refused before a trip exists")
    void refusedCodesAndNoLevel() {
        String authUrl = notion.start(admin, READ);
        assertKey(() -> notion.complete(admin, "not-a-code", param(authUrl, "state"), null),
                ErrorKey.CONNECTION_OAUTH_FAILED);
        assertThat(notion.get(admin).connected()).isFalse();

        User other = admin();
        assertKey(() -> notion.start(other, OFF), ErrorKey.INVALID_REQUEST);
        assertKey(() -> notion.start(other, null), ErrorKey.INVALID_REQUEST);
        assertThat(count("notion_connections", other)).isZero();
    }

    @Test
    @DisplayName("a code that answers another verifier is refused: the PKCE check is Notion's and the verifier never left the server")
    void aCodeForAnotherVerifier() {
        String mine = notion.start(admin, READ);
        User other = admin();
        String theirs = notion.start(other, READ);
        // fake-notion-code.<client>.<challenge>: this trip's client, the other trip's challenge.
        String[] myCode = param(mine, "code").split("\\.");
        String[] theirCode = param(theirs, "code").split("\\.");
        String swapped = myCode[0] + "." + myCode[1] + "." + theirCode[2];

        assertKey(() -> notion.complete(admin, swapped, param(mine, "state"), null), ErrorKey.CONNECTION_OAUTH_FAILED);
        assertThat(notion.get(admin).connected()).isFalse();
    }

    @Test
    @DisplayName("with Notion down the trip does not start and says why")
    void startWhileNotionIsDown() {
        // Past the day one registration is kept for, so this start has to reach Notion.
        hoursLater(72);
        workspace.setUnreachable(true);

        assertKey(() -> notion.start(admin, READ), ErrorKey.NOTION_UNREACHABLE);
        assertThat(count("notion_connections", admin)).isZero();
    }

    // ---- who issued the code ----

    @Test
    @DisplayName("a return that names another issuer is refused, connects nothing and spends the trip")
    void anotherIssuer() {
        String authUrl = notion.start(admin, READ);

        assertKey(() -> notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), "https://evil.example"),
                ErrorKey.CONNECTION_OAUTH_FAILED);

        assertThat(notion.get(admin).connected()).isFalse();
        assertKey(() -> notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), FakeNotionApi.ISSUER),
                ErrorKey.CONNECTION_TICKET_INVALID);
    }

    @Test
    @DisplayName("a return that names Notion, or names nobody, is taken")
    void theRightIssuerOrNone() {
        String authUrl = notion.start(admin, READ);
        assertThat(param(authUrl, "iss")).isEqualTo(FakeNotionApi.ISSUER);
        assertThat(notion.complete(admin, param(authUrl, "code"), param(authUrl, "state"), FakeNotionApi.ISSUER)
                .connected()).isTrue();

        User other = admin();
        String second = notion.start(other, READ);
        assertThat(notion.complete(other, param(second, "code"), param(second, "state"), " ").connected()).isTrue();
    }

    // ---- one registration for many trips ----

    @Test
    @DisplayName("two people connecting on the same day go through one registration at Notion")
    void oneRegistrationServesManyTrips() {
        notion.start(admin, READ);
        User other = admin();
        notion.start(other, ACT);

        assertThat(stored("pending_client_id", other)).isEqualTo(stored("pending_client_id", admin));
    }

    @Test
    @DisplayName("a trip that never came back makes that person's next trip register again")
    void aTripThatNeverCameBackRegistersAgain() {
        notion.start(admin, READ);
        String first = stored("pending_client_id", admin);

        String again = notion.start(admin, READ);

        assertThat(stored("pending_client_id", admin)).isNotEqualTo(first);
        assertThat(notion.complete(admin, param(again, "code"), param(again, "state"), null).connected()).isTrue();
    }

    @Test
    @DisplayName("a registration is used for a day and replaced after it")
    void aRegistrationLastsADay() {
        notion.start(admin, READ);
        String today = stored("pending_client_id", admin);

        hoursLater(25);
        User other = admin();
        notion.start(other, READ);

        assertThat(stored("pending_client_id", other)).isNotEqualTo(today);
    }

    // ---- a trip left unfinished ----

    @Test
    @DisplayName("a reconnect left half way, even twice, leaves the working connection and its client as they were")
    void anAbandonedReconnect() {
        connect(admin, READ);
        String clientId = stored("client_id", admin);

        notion.start(admin, ACT);
        notion.start(admin, ACT);

        assertThat(stored("client_id", admin)).as("the client the grant belongs to").isEqualTo(clientId);
        assertThat(stored("pending_client_id", admin)).as("the second trip registered again").isNotEqualTo(clientId);
        assertThat(notion.level(admin)).isEqualTo(READ);
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).text()).contains("Reading list");
        // And the token is still renewed with the client it was issued to.
        hoursLater(9);
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).error()).isFalse();
    }

    @Test
    @DisplayName("connecting again ends the grant from before, so Notion lists one Beyou")
    void reconnectingLeavesOneGrant() {
        int before = workspace.liveGrants();
        connect(admin, READ);
        assertThat(workspace.liveGrants()).isEqualTo(before + 1);

        ConnectionsDTO.Notion again = connect(admin, ACT);

        assertThat(workspace.liveGrants()).isEqualTo(before + 1);
        assertThat(again.level()).isEqualTo(ACT);
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).error()).isFalse();
    }

    // ---- levels ----

    @Test
    @DisplayName("a level can be lowered and raised, and a connection made for reading can be raised to acting without another trip")
    void levels() {
        connect(admin, ACT);

        assertThat(notion.setLevel(admin, OFF).level()).isEqualTo(OFF);
        assertThat(notion.usableBy(admin)).isFalse();
        assertThat(notion.describeForPrompt(admin)).contains("switched off");
        assertKey(() -> notion.read(admin, FakeNotionApi.SEARCH, A_QUERY), ErrorKey.CONNECTION_CONSENT_NEEDED);

        assertThat(notion.setLevel(admin, READ).level()).isEqualTo(READ);
        assertThat(notion.usableBy(admin)).isTrue();
        assertThat(notion.setLevel(admin, ACT).level()).isEqualTo(ACT);

        User reader = admin();
        connect(reader, READ);
        assertThat(notion.setLevel(reader, ACT).level()).isEqualTo(ACT);
    }

    @Test
    @DisplayName("changing the level with nothing connected says so")
    void levelWithoutAConnection() {
        assertKey(() -> notion.setLevel(admin, READ), ErrorKey.CONNECTION_NOT_CONNECTED);
        notion.start(admin, READ);
        assertKey(() -> notion.setLevel(admin, READ), ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    @Test
    @DisplayName("a call that needs more than the person allowed never reaches Notion")
    void aCallAboveTheLevelDoesNotRun() {
        connect(admin, ACT);
        notion.setLevel(admin, READ);
        AtomicInteger calls = new AtomicInteger();

        assertKey(() -> notion.withNotion(admin, ACT, token -> calls.incrementAndGet()), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertKey(() -> notion.act(admin, FakeNotionApi.CREATE_PAGES, A_PAGE), ErrorKey.CONNECTION_CONSENT_NEEDED);

        assertThat(calls).hasValue(0);
        String token = notion.withNotion(admin, READ, accessToken -> accessToken);
        assertThat(token).startsWith("fake-notion-access.");
    }

    // ---- what the assistant may call ----

    @Test
    @DisplayName("reading shows the tools that only read, and acting shows the ones that change Notion too")
    void theCatalogFollowsTheLevel() {
        connect(admin, ACT);
        assertThat(notion.tools(admin)).extracting(NotionApi.ToolInfo::name).containsExactly(
                FakeNotionApi.SEARCH, FakeNotionApi.FETCH, FakeNotionApi.CREATE_PAGES, FakeNotionApi.UPDATE_PAGE);

        notion.setLevel(admin, READ);
        assertThat(notion.tools(admin)).extracting(NotionApi.ToolInfo::name)
                .containsExactly(FakeNotionApi.SEARCH, FakeNotionApi.FETCH);
    }

    @Test
    @DisplayName("a tool that changes Notion cannot be called as a read, whatever the level")
    void aChangeIsNeverARead() {
        connect(admin, ACT);
        int before = workspace.changes().size();

        assertThatThrownBy(() -> notion.read(admin, FakeNotionApi.CREATE_PAGES, A_PAGE))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("queueNotionAction");
        assertThatThrownBy(() -> notion.read(admin, "drop_everything", Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("listNotionTools");

        assertThat(workspace.changes()).hasSize(before);
    }

    @Test
    @DisplayName("a proposal names a tool that exists and changes Notion, at read and act only")
    void whatMayBeProposed() {
        connect(admin, ACT);

        assertThat(notion.changingTool(admin, " " + FakeNotionApi.UPDATE_PAGE + " ").title()).isEqualTo("Update a page");
        assertThatThrownBy(() -> notion.changingTool(admin, FakeNotionApi.SEARCH))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("callNotionRead");
        assertThatThrownBy(() -> notion.changingTool(admin, "made_up"))
                .isInstanceOf(IllegalArgumentException.class);

        notion.setLevel(admin, READ);
        assertKey(() -> notion.changingTool(admin, FakeNotionApi.UPDATE_PAGE), ErrorKey.CONNECTION_CONSENT_NEEDED);

        User nobody = admin();
        assertKey(() -> notion.changingTool(nobody, FakeNotionApi.UPDATE_PAGE), ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    // ---- a refresh token that is replaced on every renewal ----

    @Test
    @DisplayName("each renewal stores the refresh token Notion handed back, so the one after it still works")
    void rotationIsKept() {
        connect(admin, READ);
        String atConnect = stored("refresh_token_enc", admin);

        hoursLater(9);
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).error()).isFalse();
        String afterFirst = stored("refresh_token_enc", admin);
        assertThat(afterFirst).startsWith("v1:").isNotEqualTo(atConnect);

        // The fake retired the token before this one at once; the real Notion keeps it a short
        // while and then ends the connection. A renewal that presented the old one hours later
        // would be refused either way and the connection marked for reconnecting.
        hoursLater(18);
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).error()).isFalse();
        assertThat(stored("refresh_token_enc", admin)).isNotEqualTo(afterFirst);
        assertThat(notion.get(admin).needsReconnect()).isFalse();
    }

    @Test
    @DisplayName("while an access token lasts it is reused and Notion is not asked for another")
    void theAccessTokenIsCached() {
        connect(admin, READ);
        String atConnect = stored("refresh_token_enc", admin);

        String first = notion.withNotion(admin, READ, token -> token);
        String second = notion.withNotion(admin, READ, token -> token);

        assertThat(second).isEqualTo(first);
        assertThat(stored("refresh_token_enc", admin)).isEqualTo(atConnect);
    }

    // ---- when Notion stops taking the grant ----

    @Test
    @DisplayName("one 401 gets a fresh token and a second try, and the connection stays")
    void oneRefusalIsRetried() {
        connect(admin, READ);
        AtomicInteger calls = new AtomicInteger();

        String answer = notion.withNotion(admin, READ, token -> {
            if (calls.incrementAndGet() == 1) {
                throw new McpAppException(McpAppException.Kind.UNAUTHORIZED, "expired early");
            }
            return "read with " + token;
        });

        assertThat(calls).hasValue(2);
        assertThat(answer).startsWith("read with fake-notion-access.");
        assertThat(notion.get(admin).needsReconnect()).isFalse();
    }

    @Test
    @DisplayName("a grant cut at Notion marks the connection for reconnecting and every level reads as off")
    void aCutGrantIsMarked() {
        connect(admin, ACT);
        workspace.cutEveryConnection();

        assertKey(() -> notion.read(admin, FakeNotionApi.SEARCH, A_QUERY), ErrorKey.CONNECTION_NOT_CONNECTED);

        ConnectionsDTO.Notion dto = notion.get(admin);
        assertThat(dto.connected()).isTrue();
        assertThat(dto.needsReconnect()).isTrue();
        assertThat(notion.level(admin)).isEqualTo(OFF);
        assertThat(notion.usableBy(admin)).isFalse();
        assertKey(() -> notion.setLevel(admin, READ), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertThat(notion.describeForPrompt(admin)).contains("connect it again");

        // Connecting again clears it.
        assertThat(connect(admin, READ).needsReconnect()).isFalse();
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).error()).isFalse();
    }

    @Test
    @DisplayName("Notion being down is not the grant being gone: the connection stays and works again afterwards")
    void downIsNotGone() {
        connect(admin, READ);
        workspace.setUnreachable(true);

        assertKey(() -> notion.read(admin, FakeNotionApi.SEARCH, A_QUERY), ErrorKey.NOTION_UNREACHABLE);
        hoursLater(9);
        assertKey(() -> notion.read(admin, FakeNotionApi.SEARCH, A_QUERY), ErrorKey.NOTION_UNREACHABLE);
        assertThat(notion.get(admin).needsReconnect()).isFalse();

        workspace.setUnreachable(false);
        assertThat(notion.read(admin, FakeNotionApi.SEARCH, A_QUERY).error()).isFalse();
    }

    @Test
    @DisplayName("a failure that is not about the grant leaves the connection as it was")
    void anOrdinaryFailureChangesNothing() {
        connect(admin, READ);

        assertKey(() -> notion.withNotion(admin, READ, token -> {
            throw new McpAppException(McpAppException.Kind.FAILED, "502");
        }), ErrorKey.NOTION_REQUEST_FAILED);

        assertThat(notion.get(admin).needsReconnect()).isFalse();
    }

    // ---- the way out ----

    @Test
    @DisplayName("disconnecting ends the grant at Notion and deletes what was stored")
    void disconnecting() {
        int before = workspace.liveGrants();
        connect(admin, ACT);

        ConnectionsDTO.Notion dto = notion.disconnect(admin);

        assertThat(dto.connected()).isFalse();
        assertThat(count("notion_connections", admin)).isZero();
        assertThat(workspace.liveGrants()).isEqualTo(before);
        assertKey(() -> notion.read(admin, FakeNotionApi.SEARCH, A_QUERY), ErrorKey.CONNECTION_NOT_CONNECTED);
        // Disconnecting twice is not an error.
        assertThat(notion.disconnect(admin).connected()).isFalse();
    }

    @Test
    @DisplayName("deleting the account ends the grant at Notion, and only once the deletion has committed")
    void theGrantEndsWithTheAccount() {
        int before = workspace.liveGrants();
        connect(admin, READ);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            notion.revokeAfterCommit(admin);
            assertThat(workspace.liveGrants()).as("a rollback would have kept the account and its grant").isEqualTo(before + 1);
        });

        assertThat(workspace.liveGrants()).isEqualTo(before);
    }

    @Test
    @DisplayName("the export says Notion is connected and how far it goes, and never carries the token")
    void theExport() {
        assertThat(notion.exportForUser(admin.getId())).isNull();
        notion.start(admin, READ);
        assertThat(notion.exportForUser(admin.getId())).as("a trip that was never finished").isNull();

        connect(admin, ACT);

        Map<String, Object> export = notion.exportForUser(admin.getId());
        assertThat(export).containsEntry("provider", "NOTION").containsEntry("level", ACT)
                .containsEntry("workspace", FakeNotionApi.WORKSPACE).containsEntry("needsReconnect", false)
                .containsKey("connectedAt");
        assertThat(export.toString()).doesNotContain("v1:", "fake-notion");
    }
}
