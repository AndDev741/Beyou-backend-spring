package beyou.beyouapp.backend.integration.connections;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static beyou.beyouapp.backend.domain.connections.GoogleSource.GMAIL;
import static beyou.beyouapp.backend.domain.connections.GoogleSource.GOOGLE_CALENDAR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.connections.ConnectionClient;
import beyou.beyouapp.backend.domain.connections.dto.ConnectionsDTO;
import beyou.beyouapp.backend.domain.connections.google.GoogleApiException;
import beyou.beyouapp.backend.domain.connections.google.fake.FakeGoogleApi;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;

/**
 * Connecting a Google account: who may finish a connection somebody started, what is kept, how
 * far the assistant may go afterwards, and what happens when Google stops taking the grant.
 */
class GoogleConnectionIT extends ConnectionsITBase {

    private static void assertKey(ThrowingCallable call, ErrorKey key) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(key));
    }

    private static ConnectionsDTO.Source source(ConnectionsDTO dto, int index) {
        return dto.google().sources().get(index);
    }

    // ---- the page before and after ----

    @Test
    @DisplayName("before anything is connected the page offers Google and shows both apps off")
    void nothingConnected() {
        ConnectionsDTO dto = connections.get(user.getId());

        assertThat(dto.available()).isTrue();
        assertThat(dto.google().connected()).isFalse();
        assertThat(dto.google().account()).isNull();
        assertThat(dto.google().sources()).extracting(ConnectionsDTO.Source::source)
                .containsExactly(GOOGLE_CALENDAR, GMAIL);
        assertThat(dto.google().sources()).allSatisfy(source -> {
            assertThat(source.level()).isEqualTo(OFF);
            assertThat(source.granted()).isEmpty();
        });
        assertThat(connections.readsAnything(user.getId())).isFalse();
    }

    @Test
    @DisplayName("a finished connection shows the account and each app at the level asked for")
    void connecting() {
        ConnectionsDTO dto = connect(user, READ, ACT);

        assertThat(dto.google().connected()).isTrue();
        assertThat(dto.google().account()).isEqualTo(FakeGoogleApi.ACCOUNT);
        assertThat(dto.google().needsReconnect()).isFalse();
        assertThat(source(dto, 0).level()).isEqualTo(READ);
        assertThat(source(dto, 0).granted()).containsExactly(READ);
        assertThat(source(dto, 1).level()).isEqualTo(ACT);
        assertThat(source(dto, 1).granted()).containsExactly(READ, ACT);
        assertThat(connections.level(user.getId(), GOOGLE_CALENDAR)).isEqualTo(READ);
        assertThat(connections.level(user.getId(), GMAIL)).isEqualTo(ACT);
        assertThat(count("connection_tickets", user)).as("the ticket is spent").isZero();
    }

    @Test
    @DisplayName("the refresh token is stored encrypted, never as Google handed it over")
    void theTokenIsEncryptedAtRest() {
        connect(user, READ, READ);

        String stored = jdbc.queryForObject("SELECT refresh_token_enc FROM connected_accounts WHERE user_id = ?",
                String.class, user.getId());
        assertThat(stored).startsWith("v1:").doesNotContain("fake-refresh");
    }

    // ---- who may finish a connection ----

    @Test
    @DisplayName("a state started by one account cannot be finished from another, and still works for its owner")
    void anotherAccountCannotFinishIt() {
        User other = account("en");
        String authUrl = connections.start(user, READ, READ, ConnectionClient.WEB);
        String code = param(authUrl, "code");
        String state = param(authUrl, "state");

        assertKey(() -> connections.complete(other, code, state), ErrorKey.CONNECTION_TICKET_INVALID);

        assertThat(count("connected_accounts", other)).isZero();
        assertThat(connections.complete(user, code, state).google().connected()).isTrue();
    }

    @Test
    @DisplayName("a state is good for one connection only")
    void aStateIsSingleUse() {
        String authUrl = connections.start(user, READ, OFF, ConnectionClient.WEB);
        connections.complete(user, param(authUrl, "code"), param(authUrl, "state"));

        assertKey(() -> connections.complete(user, param(authUrl, "code"), param(authUrl, "state")),
                ErrorKey.CONNECTION_TICKET_INVALID);
    }

    @Test
    @DisplayName("a state nobody issued, or one left too long, is refused and nothing is stored")
    void unknownAndExpiredStates() {
        assertKey(() -> connections.complete(user, "fake-code.RR", "gconn.w.made-up"),
                ErrorKey.CONNECTION_TICKET_INVALID);

        String authUrl = connections.start(user, READ, READ, ConnectionClient.MOBILE);
        assertThat(param(authUrl, "state")).startsWith("gconn.m.");
        jdbc.update("UPDATE connection_tickets SET expires_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), user.getId());
        assertKey(() -> connections.complete(user, param(authUrl, "code"), param(authUrl, "state")),
                ErrorKey.CONNECTION_TICKET_INVALID);

        assertThat(count("connected_accounts", user)).isZero();
    }

    @Test
    @DisplayName("starting again replaces the ticket from before")
    void aNewStartReplacesTheOld() {
        String first = connections.start(user, READ, READ, ConnectionClient.WEB);
        String second = connections.start(user, READ, READ, ConnectionClient.WEB);

        assertThat(count("connection_tickets", user)).isEqualTo(1);
        assertKey(() -> connections.complete(user, param(first, "code"), param(first, "state")),
                ErrorKey.CONNECTION_TICKET_INVALID);
        assertThat(connections.complete(user, param(second, "code"), param(second, "state")).google().connected())
                .isTrue();
    }

    @Test
    @DisplayName("asking for neither app is refused before a ticket exists")
    void askingForNothing() {
        assertKey(() -> connections.start(user, OFF, OFF, ConnectionClient.WEB), ErrorKey.INVALID_REQUEST);
        assertThat(count("connection_tickets", user)).isZero();
    }

    // ---- what Google gave against what was asked ----

    @Test
    @DisplayName("a box left unticked on Google's screen lowers that app, whatever was asked for")
    void anUntickedBoxLowersTheLevel() {
        String authUrl = connections.start(user, ACT, ACT, ConnectionClient.WEB);

        // The fake packs the granted scopes into the code: calendar read only, Gmail nothing.
        ConnectionsDTO dto = connections.complete(user, "fake-code.RO", param(authUrl, "state"));

        assertThat(source(dto, 0).level()).isEqualTo(READ);
        assertThat(source(dto, 1).level()).isEqualTo(OFF);
        assertThat(source(dto, 1).granted()).isEmpty();
    }

    @Test
    @DisplayName("a consent that grants neither app, or a code Google refuses, stores nothing")
    void nothingGranted() {
        String authUrl = connections.start(user, READ, READ, ConnectionClient.WEB);
        assertKey(() -> connections.complete(user, "fake-code.OO", param(authUrl, "state")),
                ErrorKey.CONNECTION_OAUTH_FAILED);

        String again = connections.start(user, READ, READ, ConnectionClient.WEB);
        assertKey(() -> connections.complete(user, "not-a-code", param(again, "state")),
                ErrorKey.CONNECTION_OAUTH_FAILED);

        assertThat(count("connected_accounts", user)).isZero();
    }

    // ---- levels ----

    @Test
    @DisplayName("a level can be lowered and raised back, and never raised above what Google granted")
    void levels() {
        connect(user, READ, OFF);

        assertKey(() -> connections.setLevel(user.getId(), GOOGLE_CALENDAR, ACT), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertKey(() -> connections.setLevel(user.getId(), GMAIL, READ), ErrorKey.CONNECTION_CONSENT_NEEDED);

        assertThat(source(connections.setLevel(user.getId(), GOOGLE_CALENDAR, OFF), 0).level()).isEqualTo(OFF);
        assertThat(connections.readsAnything(user.getId())).isFalse();
        assertThat(source(connections.setLevel(user.getId(), GOOGLE_CALENDAR, READ), 0).level()).isEqualTo(READ);
        assertThat(connections.readsAnything(user.getId())).isTrue();
    }

    @Test
    @DisplayName("changing a level with nothing connected says so")
    void levelWithoutAnAccount() {
        assertKey(() -> connections.setLevel(user.getId(), GMAIL, READ), ErrorKey.CONNECTION_NOT_CONNECTED);
    }

    @Test
    @DisplayName("a call that needs more than the person allowed never reaches Google")
    void aCallAboveTheLevelDoesNotRun() {
        connect(user, READ, OFF);
        AtomicInteger calls = new AtomicInteger();

        assertKey(() -> connections.withGoogle(user.getId(), GOOGLE_CALENDAR, ACT, token -> calls.incrementAndGet()),
                ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertKey(() -> connections.withGoogle(user.getId(), GMAIL, READ, token -> calls.incrementAndGet()),
                ErrorKey.CONNECTION_CONSENT_NEEDED);

        assertThat(calls).hasValue(0);
        String token = connections.withGoogle(user.getId(), GOOGLE_CALENDAR, READ, accessToken -> accessToken);
        assertThat(token).startsWith("fake-access.");
    }

    // ---- when Google stops taking the grant ----

    @Test
    @DisplayName("one 401 gets a fresh token and a second try, and the connection stays")
    void oneRefusalIsRetried() {
        connect(user, READ, READ);
        AtomicInteger calls = new AtomicInteger();

        String answer = connections.withGoogle(user.getId(), GMAIL, READ, token -> {
            if (calls.incrementAndGet() == 1) {
                throw new GoogleApiException(GoogleApiException.Kind.GRANT_REVOKED, "expired early");
            }
            return "read";
        });

        assertThat(answer).isEqualTo("read");
        assertThat(calls).hasValue(2);
        assertThat(connections.get(user.getId()).google().needsReconnect()).isFalse();
    }

    @Test
    @DisplayName("refused twice, the account is marked for reconnecting and every level reads as off")
    void aRevokedGrantIsMarked() {
        connect(user, ACT, ACT);

        assertKey(() -> connections.withGoogle(user.getId(), GMAIL, READ, token -> {
            throw new GoogleApiException(GoogleApiException.Kind.GRANT_REVOKED, "revoked");
        }), ErrorKey.CONNECTION_NOT_CONNECTED);

        ConnectionsDTO dto = connections.get(user.getId());
        assertThat(dto.google().connected()).isTrue();
        assertThat(dto.google().needsReconnect()).isTrue();
        assertThat(connections.level(user.getId(), GMAIL)).isEqualTo(OFF);
        assertThat(connections.readsAnything(user.getId())).isFalse();
        assertKey(() -> connections.setLevel(user.getId(), GMAIL, READ), ErrorKey.CONNECTION_CONSENT_NEEDED);
        assertThat(connections.describeForPrompt(user.getId())).contains("connect again");

        // Connecting again clears it.
        assertThat(connect(user, READ, READ).google().needsReconnect()).isFalse();
    }

    @Test
    @DisplayName("a failure that is not about the grant leaves the connection as it was")
    void anOrdinaryFailureChangesNothing() {
        connect(user, READ, READ);

        assertKey(() -> connections.withGoogle(user.getId(), GMAIL, READ, token -> {
            throw new GoogleApiException(GoogleApiException.Kind.API_DISABLED, "off");
        }), ErrorKey.GOOGLE_API_DISABLED);
        assertKey(() -> connections.withGoogle(user.getId(), GMAIL, READ, token -> {
            throw new GoogleApiException(GoogleApiException.Kind.FAILED, "502");
        }), ErrorKey.GOOGLE_REQUEST_FAILED);
        assertKey(() -> connections.withGoogle(user.getId(), GMAIL, READ, token -> {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_FOUND, "gone");
        }), ErrorKey.GOOGLE_ITEM_NOT_FOUND);

        assertThat(connections.get(user.getId()).google().needsReconnect()).isFalse();
    }

    // ---- the way out ----

    @Test
    @DisplayName("disconnecting deletes what was stored and switches the assistant's own check off")
    void disconnecting() {
        connect(user, READ, READ);
        jdbc.update("INSERT INTO agent_proactive (user_id, enabled, unread, created_at, updated_at) "
                + "VALUES (?, true, false, now(), now())", user.getId());

        ConnectionsDTO dto = connections.disconnect(user.getId());

        assertThat(dto.google().connected()).isFalse();
        assertThat(count("connected_accounts", user)).isZero();
        assertThat(jdbc.queryForObject("SELECT enabled FROM agent_proactive WHERE user_id = ?", Boolean.class,
                user.getId())).isFalse();
        assertKey(() -> connections.withGoogle(user.getId(), GMAIL, READ, token -> token),
                ErrorKey.CONNECTION_NOT_CONNECTED);
        // Disconnecting twice is not an error.
        assertThat(connections.disconnect(user.getId()).google().connected()).isFalse();
    }

    // ---- what the assistant is told ----

    @Test
    @DisplayName("the assistant's prompt says what is connected and how far it may go")
    void promptLine() {
        // Connected apps is named by where it is on both clients. The assistant has no page to link.
        assertThat(connections.describeForPrompt(user.getId()))
                .contains("No outside app is connected", "/second-brain").doesNotContain("/assistant");

        connect(user, READ, ACT);

        assertThat(connections.describeForPrompt(user.getId()))
                .contains("Google Calendar: read only", "Gmail: read and act", "/second-brain")
                .doesNotContain("/assistant");
        assertThat(List.of(connections.describeForPrompt(user.getId()))).noneMatch(line -> line.contains("{"));
    }
}
