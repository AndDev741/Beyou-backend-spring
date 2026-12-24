package beyou.beyouapp.backend.domain.connections.google;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static beyou.beyouapp.backend.domain.connections.GoogleSource.GMAIL;
import static beyou.beyouapp.backend.domain.connections.GoogleSource.GOOGLE_CALENDAR;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Which scopes Beyou asks Google for and what it concludes from the ones it was given. A
 * mistake here either asks people for more than the feature needs or lets the assistant act
 * on a grant that does not cover it.
 */
class GoogleScopesTest {

    @Test
    @DisplayName("reading asks for the read-only scopes and nothing that writes")
    void readingAsksForReadOnly() {
        assertThat(GoogleScopes.toRequest(READ, READ)).containsExactlyInAnyOrder(
                GoogleScopes.OPENID, GoogleScopes.EMAIL,
                GoogleScopes.CALENDAR_EVENTS_READONLY, GoogleScopes.GMAIL_READONLY);
    }

    @Test
    @DisplayName("acting adds the events scope for the calendar and gmail.send beside gmail.readonly")
    void actingAsksForTheWritingScopes() {
        assertThat(GoogleScopes.toRequest(ACT, ACT)).containsExactlyInAnyOrder(
                GoogleScopes.OPENID, GoogleScopes.EMAIL,
                GoogleScopes.CALENDAR_EVENTS, GoogleScopes.GMAIL_READONLY, GoogleScopes.GMAIL_SEND);
    }

    @Test
    @DisplayName("an app left off asks for none of its scopes")
    void anAppLeftOffAsksForNothing() {
        assertThat(GoogleScopes.toRequest(READ, OFF))
                .containsExactlyInAnyOrder(GoogleScopes.OPENID, GoogleScopes.EMAIL, GoogleScopes.CALENDAR_EVENTS_READONLY);
        assertThat(GoogleScopes.toRequest(OFF, ACT)).doesNotContain(
                GoogleScopes.CALENDAR_EVENTS, GoogleScopes.CALENDAR_EVENTS_READONLY);
    }

    @Test
    @DisplayName("the level in effect follows what Google granted, box by box")
    void grantedLevels() {
        assertThat(GoogleScopes.granted(GOOGLE_CALENDAR, Set.of(GoogleScopes.CALENDAR_EVENTS))).isEqualTo(ACT);
        assertThat(GoogleScopes.granted(GOOGLE_CALENDAR, Set.of(GoogleScopes.CALENDAR_EVENTS_READONLY))).isEqualTo(READ);
        assertThat(GoogleScopes.granted(GOOGLE_CALENDAR, Set.of(GoogleScopes.GMAIL_READONLY))).isEqualTo(OFF);
        assertThat(GoogleScopes.granted(GMAIL, Set.of(GoogleScopes.GMAIL_READONLY))).isEqualTo(READ);
        assertThat(GoogleScopes.granted(GMAIL, Set.of(GoogleScopes.GMAIL_READONLY, GoogleScopes.GMAIL_SEND))).isEqualTo(ACT);
    }

    @Test
    @DisplayName("gmail.send alone is not a Gmail connection: a reply needs the message it answers")
    void sendingAloneIsNothing() {
        assertThat(GoogleScopes.granted(GMAIL, Set.of(GoogleScopes.GMAIL_SEND))).isEqualTo(OFF);
    }

    @Test
    @DisplayName("a token answer's scope line is read whatever its spacing, with Google's long name for email")
    void parse() {
        assertThat(GoogleScopes.parse("openid  https://www.googleapis.com/auth/userinfo.email "
                + GoogleScopes.GMAIL_READONLY))
                .containsExactly(GoogleScopes.OPENID, GoogleScopes.EMAIL, GoogleScopes.GMAIL_READONLY);
        assertThat(GoogleScopes.parse(null)).isEmpty();
        assertThat(GoogleScopes.parse("  ")).isEmpty();
    }
}
