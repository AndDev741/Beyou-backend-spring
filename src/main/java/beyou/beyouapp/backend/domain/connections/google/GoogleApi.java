package beyou.beyouapp.backend.domain.connections.google;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/**
 * Everything Beyou asks of Google for a connected account, and nothing about how it is asked.
 *
 * <p>One interface on purpose. Today the calls go straight to Google's REST APIs
 * ({@link GoogleRestApi}). From 1 February 2027 Google requires its own MCP servers for
 * assistants like this one, and that swap is a second implementation of this interface with
 * no caller changed. The end-to-end profile runs a third, which needs no Google at all
 * ({@code fake.FakeGoogleApi}).
 *
 * <p>Every method that takes an access token throws {@link GoogleApiException} and nothing
 * else. Nothing here stores anything.
 */
public interface GoogleApi {

    /** Whether the server has a Google client to speak with. False hides the feature. */
    boolean available();

    /**
     * The address of Google's consent screen.
     *
     * @param state     what Google hands back untouched
     * @param scopes    the full scope addresses to ask for
     * @param loginHint an address to preselect, or null
     */
    String authUrl(String state, Set<String> scopes, String loginHint);

    /** Trades the code Google returned for tokens. */
    Grant exchangeCode(String code);

    /** A fresh access token from a stored refresh token. */
    AccessToken refresh(String refreshToken);

    /** Ends the grant at Google. True when Google confirmed it. Never throws. */
    boolean revoke(String token);

    /** Events of the primary calendar that overlap the window, in start order. */
    List<CalendarEvent> listEvents(String accessToken, Instant from, Instant to, ZoneId zone, int max);

    CreatedEvent insertEvent(String accessToken, NewEvent event, ZoneId zone);

    /** Messages matching a Gmail search, newest first, without their bodies. */
    List<MailSummary> searchMail(String accessToken, String query, int max);

    MailMessage readMail(String accessToken, String messageId);

    /** Sends one plain-text message and returns its id. */
    String sendMail(String accessToken, OutgoingMail mail);

    /** What a code exchange gives: the long-lived token, a first short-lived one, and what was granted. */
    record Grant(String refreshToken, String accessToken, long expiresInSeconds, Set<String> scopes, String email) {}

    record AccessToken(String token, long expiresInSeconds, Set<String> scopes) {}

    /**
     * @param start   null for an all-day event
     * @param end     null for an all-day event
     * @param endDate the last day of an all-day event, inclusive
     * @param updated when Google last saw the event change, or null
     */
    record CalendarEvent(String id, String title, LocalDate date, LocalTime start, LocalDate endDate,
            LocalTime end, String location, String description, String organizer, int attendees,
            String link, Instant updated) {

        public boolean allDay() {
            return start == null;
        }
    }

    /** @param start null with {@code end} null for an all-day event */
    record NewEvent(String title, LocalDate date, LocalTime start, LocalTime end, String description,
            String location) {}

    record CreatedEvent(String id, String link) {}

    record MailSummary(String id, String threadId, String from, String subject, Instant date,
            String snippet, boolean unread) {}

    /** @param body plain text, already cut to {@link GoogleRestApi#MAIL_BODY_MAX} */
    record MailMessage(String id, String threadId, String from, String to, String subject, Instant date,
            String body, String messageIdHeader) {}

    /**
     * @param threadId        the thread to answer in, or null for a new conversation
     * @param inReplyToHeader the Message-ID header of the message answered, or null
     */
    record OutgoingMail(List<String> to, String subject, String body, String threadId, String inReplyToHeader) {}
}
