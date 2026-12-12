package beyou.beyouapp.backend.domain.connections.befree;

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
import beyou.beyouapp.backend.domain.connections.befree.fake.FakeBefreeApi;
import beyou.beyouapp.backend.domain.connections.dto.ConnectionsDTO;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.integration.connections.ConnectionsITBase;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.enums.UserRole;

/**
 * Connecting beFree: who is shown it at all, who may finish a trip somebody started, what is
 * kept, how far the assistant may go afterwards, and what happens to a refresh token that
 * beFree replaces on every renewal.
 */
class BefreeConnectionIT extends ConnectionsITBase {

    @Autowired private BefreeConnectionService befree;
    @Autowired private FakeBefreeApi ledger;
    @Autowired private PlatformTransactionManager transactions;

    private User admin;

    @BeforeEach
    void anAdministrator() {
        admin = admin();
    }

    @AfterEach
    void backToNow() {
        befree.setClock(Clock.systemUTC());
        ledger.setUnreachable(false);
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
    private ConnectionsDTO.Befree connect(User account, ConnectionLevel level) {
        String authUrl = befree.start(account, level);
        return befree.complete(account, param(authUrl, "code"), param(authUrl, "state"));
    }

    private String stored(String column, User account) {
        return jdbc.queryForObject("SELECT " + column + " FROM befree_connections WHERE user_id = ?", String.class,
                account.getId());
    }

    private void hoursLater(int hours) {
        befree.setClock(Clock.fixed(Instant.now().plus(Duration.ofHours(hours)), ZoneOffset.UTC));
    }

    // ---- who is shown beFree ----

    @Test
    @DisplayName("an ordinary account is not shown beFree: no block on the page, no trip, no tool, no line in the prompt")
    void onlyAnAdministrator() {
        assertThat(befree.availableTo(user)).isFalse();
        assertThat(befree.get(user)).isNull();
        assertKey(() -> befree.start(user, READ), ErrorKey.CONNECTION_UNAVAILABLE);
        assertKey(() -> befree.complete(user, "fake-befree-code.r.x.y", "bfconn.w.made-up"),
                ErrorKey.CONNECTION_UNAVAILABLE);
        assertKey(() -> befree.setLevel(user, READ), ErrorKey.CONNECTION_UNAVAILABLE);
        assertKey(() -> befree.disconnect(user), ErrorKey.CONNECTION_UNAVAILABLE);
        assertThat(befree.level(user)).isEqualTo(OFF);
        assertThat(befree.usableBy(user)).isFalse();
        assertThat(befree.describeForPrompt(user)).isEmpty();
        assertThat(count("befree_connections", user)).isZero();
    }

    @Test
    @DisplayName("an account that lost the administrator role keeps its row and can no longer read through it")
    void aDemotedAccount() {
        connect(admin, ACT);
        assertThat(befree.usableBy(admin)).isTrue();

        admin.setUserRole(UserRole.USER);
        User demoted = userRepository.saveAndFlush(admin);

        assertThat(befree.get(demoted)).isNull();
        assertThat(befree.usableBy(demoted)).isFalse();
        assertKey(() -> befree.read(demoted, FakeBefreeApi.MONTH_SUMMARY, Map.of()), ErrorKey.CONNECTION_NOT_CONNECTED);
        assertKey(() -> befree.act(demoted, FakeBefreeApi.ADD_TRANSACTION, Map.of("amount", -1)),
                ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    // ---- the page before and after ----

    @Test
    @DisplayName("before the trip the administrator sees beFree offered and off")
    void nothingConnected() {
        ConnectionsDTO.Befree dto = befree.get(admin);

        assertThat(dto.connected()).isFalse();
        assertThat(dto.needsReconnect()).isFalse();
        assertThat(dto.level()).isEqualTo(OFF);
        assertThat(dto.granted()).isEmpty();
        assertThat(dto.connectedAt()).isNull();
        assertThat(befree.usableBy(admin)).isFalse();
        assertThat(befree.describeForPrompt(admin)).contains("beFree", "not connected", "/second-brain")
                .doesNotContain("/assistant");
    }

    @Test
    @DisplayName("a trip that allowed reading connects at read only, with changing out of reach")
    void connectingToRead() {
        ConnectionsDTO.Befree dto = connect(admin, READ);

        assertThat(dto.connected()).isTrue();
        assertThat(dto.level()).isEqualTo(READ);
        assertThat(dto.granted()).containsExactly(READ);
        assertThat(dto.connectedAt()).isNotNull();
        assertThat(befree.level(admin)).isEqualTo(READ);
        assertThat(befree.describeForPrompt(admin)).contains("read only", "listBefreeTools", "callBefreeRead")
                .doesNotContain("queueBefreeAction");
    }

    @Test
    @DisplayName("a trip that allowed changes connects at read and act")
    void connectingToAct() {
        ConnectionsDTO.Befree dto = connect(admin, ACT);

        assertThat(dto.level()).isEqualTo(ACT);
        assertThat(dto.granted()).containsExactly(READ, ACT);
        assertThat(befree.describeForPrompt(admin)).contains("read and act", "queueBefreeAction", "waits for their OK")
                // Seen with the live model on 2026-12-12: a "beFree ledger" link that led to
                // /second-brain, and a held updateChatContext call after a ledger read.
                .contains("never write a link for it", "updateChatContext among them");
    }

    @Test
    @DisplayName("asking for changes here and allowing only reading at beFree ends at read only")
    void whatBefreeAllowedIsTheCeiling() {
        String authUrl = befree.start(admin, ACT);
        // The fake packs what was allowed into the code: "w" for changes, "r" for reading.
        String readOnlyCode = param(authUrl, "code").replace("fake-befree-code.w.", "fake-befree-code.r.");

        ConnectionsDTO.Befree dto = befree.complete(admin, readOnlyCode, param(authUrl, "state"));

        assertThat(dto.level()).isEqualTo(READ);
        assertThat(dto.granted()).containsExactly(READ);
        assertKey(() -> befree.setLevel(admin, ACT), ErrorKey.CONNECTION_CONSENT_NEEDED);
    }

    @Test
    @DisplayName("the refresh token and the PKCE verifier are stored encrypted, and the trip's columns are cleared at the end")
    void whatIsKept() {
        String authUrl = befree.start(admin, READ);

        assertThat(stored("pending_verifier_enc", admin)).startsWith("v1:");
        assertThat(stored("pending_state_hash", admin)).hasSize(64).doesNotContain(param(authUrl, "state"));
        assertThat(stored("refresh_token_enc", admin)).isNull();

        befree.complete(admin, param(authUrl, "code"), param(authUrl, "state"));

        assertThat(stored("refresh_token_enc", admin)).startsWith("v1:").doesNotContain("fake-befree-refresh");
        assertThat(stored("pending_verifier_enc", admin)).isNull();
        assertThat(stored("pending_state_hash", admin)).isNull();
        assertThat(stored("pending_client_id", admin)).isNull();
        assertThat(stored("client_id", admin)).startsWith("client_fake");
    }

    // ---- who may finish a trip ----

    @Test
    @DisplayName("the state starts with bfconn.w. so the web app can tell this return from Google's")
    void theStatePrefix() {
        assertThat(param(befree.start(admin, READ), "state")).startsWith("bfconn.w.");
    }

    @Test
    @DisplayName("a trip started by one administrator cannot be finished by another, and still works for its owner")
    void anotherAccountCannotFinishIt() {
        User other = admin();
        String authUrl = befree.start(admin, READ);
        String code = param(authUrl, "code");
        String state = param(authUrl, "state");

        assertKey(() -> befree.complete(other, code, state), ErrorKey.CONNECTION_TICKET_INVALID);

        assertThat(count("befree_connections", other)).isZero();
        assertThat(befree.complete(admin, code, state).connected()).isTrue();
    }

    @Test
    @DisplayName("a state is good for one connection only")
    void aStateIsSingleUse() {
        String authUrl = befree.start(admin, READ);
        befree.complete(admin, param(authUrl, "code"), param(authUrl, "state"));

        assertKey(() -> befree.complete(admin, param(authUrl, "code"), param(authUrl, "state")),
                ErrorKey.CONNECTION_TICKET_INVALID);
    }

    @Test
    @DisplayName("a state nobody issued, or one left too long, is refused and nothing is connected")
    void unknownAndExpiredStates() {
        assertKey(() -> befree.complete(admin, "fake-befree-code.r.x.y", "bfconn.w.made-up"),
                ErrorKey.CONNECTION_TICKET_INVALID);

        String authUrl = befree.start(admin, READ);
        jdbc.update("UPDATE befree_connections SET pending_expires_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), admin.getId());
        assertKey(() -> befree.complete(admin, param(authUrl, "code"), param(authUrl, "state")),
                ErrorKey.CONNECTION_TICKET_INVALID);

        assertThat(befree.get(admin).connected()).isFalse();
    }

    @Test
    @DisplayName("starting again replaces the trip from before")
    void aNewStartReplacesTheOld() {
        String first = befree.start(admin, READ);
        String second = befree.start(admin, READ);

        assertKey(() -> befree.complete(admin, param(first, "code"), param(first, "state")),
                ErrorKey.CONNECTION_TICKET_INVALID);
        assertThat(befree.complete(admin, param(second, "code"), param(second, "state")).connected()).isTrue();
    }

    @Test
    @DisplayName("a code beFree refuses connects nothing, and asking for no level is refused before a trip exists")
    void refusedCodesAndNoLevel() {
        String authUrl = befree.start(admin, READ);
        assertKey(() -> befree.complete(admin, "not-a-code", param(authUrl, "state")), ErrorKey.CONNECTION_OAUTH_FAILED);
        assertThat(befree.get(admin).connected()).isFalse();

        User other = admin();
        assertKey(() -> befree.start(other, OFF), ErrorKey.INVALID_REQUEST);
        assertKey(() -> befree.start(other, null), ErrorKey.INVALID_REQUEST);
        assertThat(count("befree_connections", other)).isZero();
    }

    @Test
    @DisplayName("a code that answers another verifier is refused: the PKCE check is beFree's and the verifier never left the server")
    void aCodeForAnotherVerifier() {
        String mine = befree.start(admin, READ);
        User other = admin();
        String theirs = befree.start(other, READ);
        // fake-befree-code.<r|w>.<client>.<challenge>: this account's client, the other trip's challenge.
        String[] myCode = param(mine, "code").split("\\.");
        String[] theirCode = param(theirs, "code").split("\\.");
        String swapped = myCode[0] + "." + myCode[1] + "." + myCode[2] + "." + theirCode[3];

        assertKey(() -> befree.complete(admin, swapped, param(mine, "state")), ErrorKey.CONNECTION_OAUTH_FAILED);
        assertThat(befree.get(admin).connected()).isFalse();
    }

    @Test
    @DisplayName("with beFree down the trip does not start and says why")
    void startWhileBefreeIsDown() {
        ledger.setUnreachable(true);

        assertKey(() -> befree.start(admin, READ), ErrorKey.BEFREE_UNREACHABLE);
        assertThat(count("befree_connections", admin)).isZero();
    }

    // ---- a trip left unfinished ----

    @Test
    @DisplayName("a reconnect left half way leaves the working connection as it was")
    void anAbandonedReconnect() {
        connect(admin, READ);
        String clientId = stored("client_id", admin);

        befree.start(admin, ACT);

        assertThat(stored("client_id", admin)).as("the client the grant belongs to").isEqualTo(clientId);
        assertThat(befree.level(admin)).isEqualTo(READ);
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).text()).contains("income 3200.00 EUR");
        // And the token is still renewed with the client it was issued to.
        hoursLater(2);
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).error()).isFalse();
    }

    @Test
    @DisplayName("connecting again ends the grant from before, so beFree lists one Beyou")
    void reconnectingLeavesOneGrant() {
        int before = ledger.liveGrants();
        connect(admin, READ);
        assertThat(ledger.liveGrants()).isEqualTo(before + 1);

        ConnectionsDTO.Befree again = connect(admin, ACT);

        assertThat(ledger.liveGrants()).isEqualTo(before + 1);
        assertThat(again.level()).isEqualTo(ACT);
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).error()).isFalse();
    }

    // ---- levels ----

    @Test
    @DisplayName("a level can be lowered and raised back, and never above what was allowed at beFree")
    void levels() {
        connect(admin, ACT);

        assertThat(befree.setLevel(admin, OFF).level()).isEqualTo(OFF);
        assertThat(befree.usableBy(admin)).isFalse();
        assertThat(befree.describeForPrompt(admin)).contains("switched off");
        assertKey(() -> befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()), ErrorKey.CONNECTION_CONSENT_NEEDED);

        assertThat(befree.setLevel(admin, READ).level()).isEqualTo(READ);
        assertThat(befree.usableBy(admin)).isTrue();
        assertThat(befree.setLevel(admin, ACT).level()).isEqualTo(ACT);

        User reader = admin();
        connect(reader, READ);
        assertKey(() -> befree.setLevel(reader, ACT), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertThat(befree.level(reader)).isEqualTo(READ);
    }

    @Test
    @DisplayName("changing the level with nothing connected says so")
    void levelWithoutAConnection() {
        assertKey(() -> befree.setLevel(admin, READ), ErrorKey.CONNECTION_NOT_CONNECTED);
        befree.start(admin, READ);
        assertKey(() -> befree.setLevel(admin, READ), ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    @Test
    @DisplayName("a call that needs more than the person allowed never reaches beFree")
    void aCallAboveTheLevelDoesNotRun() {
        connect(admin, ACT);
        befree.setLevel(admin, READ);
        AtomicInteger calls = new AtomicInteger();

        assertKey(() -> befree.withBefree(admin, ACT, token -> calls.incrementAndGet()), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertKey(() -> befree.act(admin, FakeBefreeApi.ADD_TRANSACTION, Map.of("amount", -5, "description", "x")),
                ErrorKey.CONNECTION_CONSENT_NEEDED);

        assertThat(calls).hasValue(0);
        String token = befree.withBefree(admin, READ, accessToken -> accessToken);
        assertThat(token).startsWith("fake-befree-access.");
    }

    // ---- what the assistant may call ----

    @Test
    @DisplayName("reading shows the read-only tools, and acting shows the ones that change the ledger too")
    void theCatalogFollowsTheLevel() {
        connect(admin, ACT);
        assertThat(befree.tools(admin)).extracting(BefreeApi.ToolInfo::name).containsExactly(
                FakeBefreeApi.MONTH_SUMMARY, FakeBefreeApi.LIST_TRANSACTIONS, FakeBefreeApi.ADD_TRANSACTION,
                FakeBefreeApi.SET_BUDGET);

        befree.setLevel(admin, READ);
        assertThat(befree.tools(admin)).extracting(BefreeApi.ToolInfo::name)
                .containsExactly(FakeBefreeApi.MONTH_SUMMARY, FakeBefreeApi.LIST_TRANSACTIONS);
    }

    @Test
    @DisplayName("a tool that changes the ledger cannot be called as a read, whatever the level")
    void aChangeIsNeverARead() {
        connect(admin, ACT);
        int before = ledger.ledger().size();

        assertThatThrownBy(() -> befree.read(admin, FakeBefreeApi.ADD_TRANSACTION,
                Map.of("amount", -5, "description", "x")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("queueBefreeAction");
        assertThatThrownBy(() -> befree.read(admin, "drop_everything", Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("listBefreeTools");

        assertThat(ledger.ledger()).hasSize(before);
    }

    @Test
    @DisplayName("a proposal names a tool that exists and changes the ledger, at read and act only")
    void whatMayBeProposed() {
        connect(admin, ACT);

        assertThat(befree.changingTool(admin, " " + FakeBefreeApi.SET_BUDGET + " ").title()).isEqualTo("Set a budget");
        assertThatThrownBy(() -> befree.changingTool(admin, FakeBefreeApi.MONTH_SUMMARY))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("callBefreeRead");
        assertThatThrownBy(() -> befree.changingTool(admin, "made_up"))
                .isInstanceOf(IllegalArgumentException.class);

        befree.setLevel(admin, READ);
        assertKey(() -> befree.changingTool(admin, FakeBefreeApi.SET_BUDGET), ErrorKey.CONNECTION_CONSENT_NEEDED);

        User nobody = admin();
        assertKey(() -> befree.changingTool(nobody, FakeBefreeApi.SET_BUDGET), ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    // ---- a refresh token that is replaced on every renewal ----

    @Test
    @DisplayName("each renewal stores the refresh token beFree handed back, so the one after it still works")
    void rotationIsKept() {
        connect(admin, READ);
        String atConnect = stored("refresh_token_enc", admin);

        hoursLater(2);
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).error()).isFalse();
        String afterFirst = stored("refresh_token_enc", admin);
        assertThat(afterFirst).startsWith("v1:").isNotEqualTo(atConnect);

        // The fake retired the token before this one at once; the real beFree gives it a minute
        // and then ends the connection. A renewal that presented the old one hours later would
        // be refused either way and the connection marked for reconnecting.
        hoursLater(4);
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).error()).isFalse();
        assertThat(stored("refresh_token_enc", admin)).isNotEqualTo(afterFirst);
        assertThat(befree.get(admin).needsReconnect()).isFalse();
    }

    @Test
    @DisplayName("inside the hour the access token is reused and beFree is not asked for another")
    void theAccessTokenIsCached() {
        connect(admin, READ);
        String atConnect = stored("refresh_token_enc", admin);

        String first = befree.withBefree(admin, READ, token -> token);
        String second = befree.withBefree(admin, READ, token -> token);

        assertThat(second).isEqualTo(first);
        assertThat(stored("refresh_token_enc", admin)).isEqualTo(atConnect);
    }

    // ---- when beFree stops taking the grant ----

    @Test
    @DisplayName("one 401 gets a fresh token and a second try, and the connection stays")
    void oneRefusalIsRetried() {
        connect(admin, READ);
        AtomicInteger calls = new AtomicInteger();

        String answer = befree.withBefree(admin, READ, token -> {
            if (calls.incrementAndGet() == 1) {
                throw new McpAppException(McpAppException.Kind.UNAUTHORIZED, "expired early");
            }
            return "read with " + token;
        });

        assertThat(calls).hasValue(2);
        assertThat(answer).startsWith("read with fake-befree-access.");
        assertThat(befree.get(admin).needsReconnect()).isFalse();
    }

    @Test
    @DisplayName("a grant cut at beFree marks the connection for reconnecting and every level reads as off")
    void aCutGrantIsMarked() {
        connect(admin, ACT);
        ledger.cutEveryConnection();

        assertKey(() -> befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()), ErrorKey.CONNECTION_NOT_CONNECTED);

        ConnectionsDTO.Befree dto = befree.get(admin);
        assertThat(dto.connected()).isTrue();
        assertThat(dto.needsReconnect()).isTrue();
        assertThat(befree.level(admin)).isEqualTo(OFF);
        assertThat(befree.usableBy(admin)).isFalse();
        assertKey(() -> befree.setLevel(admin, READ), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertThat(befree.describeForPrompt(admin)).contains("connect it again");

        // Connecting again clears it.
        assertThat(connect(admin, READ).needsReconnect()).isFalse();
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).error()).isFalse();
    }

    @Test
    @DisplayName("beFree being down is not the grant being gone: the connection stays and works again afterwards")
    void downIsNotGone() {
        connect(admin, READ);
        ledger.setUnreachable(true);

        assertKey(() -> befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()), ErrorKey.BEFREE_UNREACHABLE);
        hoursLater(2);
        assertKey(() -> befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()), ErrorKey.BEFREE_UNREACHABLE);
        assertThat(befree.get(admin).needsReconnect()).isFalse();

        ledger.setUnreachable(false);
        assertThat(befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()).error()).isFalse();
    }

    @Test
    @DisplayName("a failure that is not about the grant leaves the connection as it was")
    void anOrdinaryFailureChangesNothing() {
        connect(admin, READ);

        assertKey(() -> befree.withBefree(admin, READ, token -> {
            throw new McpAppException(McpAppException.Kind.FAILED, "502");
        }), ErrorKey.BEFREE_REQUEST_FAILED);

        assertThat(befree.get(admin).needsReconnect()).isFalse();
    }

    // ---- the way out ----

    @Test
    @DisplayName("disconnecting ends the grant at beFree and deletes what was stored")
    void disconnecting() {
        int before = ledger.liveGrants();
        connect(admin, ACT);

        ConnectionsDTO.Befree dto = befree.disconnect(admin);

        assertThat(dto.connected()).isFalse();
        assertThat(count("befree_connections", admin)).isZero();
        assertThat(ledger.liveGrants()).isEqualTo(before);
        assertKey(() -> befree.read(admin, FakeBefreeApi.MONTH_SUMMARY, Map.of()), ErrorKey.CONNECTION_NOT_CONNECTED);
        // Disconnecting twice is not an error.
        assertThat(befree.disconnect(admin).connected()).isFalse();
    }

    @Test
    @DisplayName("deleting the account ends the grant at beFree, and only once the deletion has committed")
    void theGrantEndsWithTheAccount() {
        int before = ledger.liveGrants();
        connect(admin, READ);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            befree.revokeAfterCommit(admin);
            assertThat(ledger.liveGrants()).as("a rollback would have kept the account and its grant").isEqualTo(before + 1);
        });

        assertThat(ledger.liveGrants()).isEqualTo(before);
    }

    @Test
    @DisplayName("the export says beFree is connected and how far it goes, and never carries the token")
    void theExport() {
        assertThat(befree.exportForUser(admin.getId())).isNull();
        befree.start(admin, READ);
        assertThat(befree.exportForUser(admin.getId())).as("a trip that was never finished").isNull();

        connect(admin, ACT);

        Map<String, Object> export = befree.exportForUser(admin.getId());
        assertThat(export).containsEntry("provider", "BEFREE").containsEntry("level", ACT)
                .containsEntry("mayChangeTheLedger", true).containsEntry("needsReconnect", false)
                .containsKey("connectedAt");
        assertThat(export.toString()).doesNotContain("v1:", "fake-befree");
    }
}
