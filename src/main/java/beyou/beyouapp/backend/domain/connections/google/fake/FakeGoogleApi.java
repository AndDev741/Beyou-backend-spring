package beyou.beyouapp.backend.domain.connections.google.fake;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.connections.google.GoogleApi;
import beyou.beyouapp.backend.domain.connections.google.GoogleApiException;
import beyou.beyouapp.backend.domain.connections.google.GoogleApiException.Kind;
import beyou.beyouapp.backend.domain.connections.google.GoogleScopes;
import lombok.extern.slf4j.Slf4j;

/**
 * A Google that lives in memory, for the end-to-end stack and for local work without a Google
 * Cloud project. Switched on with {@code connections.google.fake=true} and refused under the
 * {@code prod} profile: with the flag set there no {@link GoogleApi} bean exists and the
 * server does not start, which is the right way for that mistake to end.
 *
 * <p>The consent screen is skipped: {@link #authUrl} returns a path straight back into the app
 * with a code this class recognises. The scopes asked for are packed into that code so the
 * exchange can grant exactly them, as a person who ticked every box would have.
 *
 * <p>The calendar and the mailbox are the same for every account and are built from today's
 * date, so a test reads something that looks like a real week. Events added and mail sent are
 * kept in two lists a test can look at.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "connections.google.fake", havingValue = "true")
@Slf4j
public class FakeGoogleApi implements GoogleApi {

    public static final String ACCOUNT = "person@example.com";
    static final String CODE_PREFIX = "fake-code.";
    private static final String REFRESH_PREFIX = "fake-refresh.";
    private static final String ACCESS_PREFIX = "fake-access.";

    private final List<NewEvent> insertedEvents = new CopyOnWriteArrayList<>();
    /** When each of them was added, in the same order: what a real event's "updated" would say. */
    private final List<Instant> insertedAt = new CopyOnWriteArrayList<>();
    private final List<OutgoingMail> sentMail = new CopyOnWriteArrayList<>();

    public FakeGoogleApi() {
        log.warn("connections.google.fake is on: Google is an in-memory stand-in, nothing reaches Google");
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String authUrl(String state, Set<String> scopes, String loginHint) {
        // Relative, so it lands on whatever address the app is being served from.
        return "/?code=" + CODE_PREFIX + pack(scopes) + "&state=" + state;
    }

    @Override
    public Grant exchangeCode(String code) {
        if (code == null || !code.startsWith(CODE_PREFIX)) {
            throw new GoogleApiException(Kind.GRANT_REVOKED, "Not a code the fake Google issued");
        }
        String packed = code.substring(CODE_PREFIX.length());
        return new Grant(REFRESH_PREFIX + packed, ACCESS_PREFIX + packed, 3600, unpack(packed), ACCOUNT);
    }

    @Override
    public AccessToken refresh(String refreshToken) {
        if (refreshToken == null || !refreshToken.startsWith(REFRESH_PREFIX)) {
            throw new GoogleApiException(Kind.GRANT_REVOKED, "Not a refresh token the fake Google issued");
        }
        String packed = refreshToken.substring(REFRESH_PREFIX.length());
        return new AccessToken(ACCESS_PREFIX + packed, 3600, unpack(packed));
    }

    @Override
    public boolean revoke(String token) {
        return true;
    }

    @Override
    public List<CalendarEvent> listEvents(String accessToken, Instant from, Instant to, ZoneId zone, int max) {
        LocalDate today = LocalDate.now(zone);
        Instant seeded = Instant.now().minus(3, ChronoUnit.DAYS);
        List<CalendarEvent> all = new ArrayList<>();
        all.add(new CalendarEvent("fake-event-1", "Team sync", today, LocalTime.of(10, 0), today,
                LocalTime.of(10, 30), "Video call", null, "lead@example.com", 4,
                "https://calendar.google.com/calendar/event?eid=fake-event-1", seeded));
        all.add(new CalendarEvent("fake-event-2", "Dentist", today.plusDays(1), LocalTime.of(18, 0),
                today.plusDays(1), LocalTime.of(19, 0), "Main Street 12", null, ACCOUNT, 0,
                "https://calendar.google.com/calendar/event?eid=fake-event-2", seeded));
        List<NewEvent> inserted = List.copyOf(insertedEvents);
        List<Instant> at = List.copyOf(insertedAt);
        for (int index = 0; index < inserted.size(); index++) {
            NewEvent event = inserted.get(index);
            all.add(new CalendarEvent("fake-added-" + (index + 1), event.title(), event.date(), event.start(),
                    event.date(), event.end(), event.location(), event.description(), ACCOUNT, 0,
                    "https://calendar.google.com/calendar/event?eid=fake-added-" + (index + 1),
                    index < at.size() ? at.get(index) : seeded));
        }
        return all.stream()
                .filter(event -> {
                    Instant startsAt = event.date()
                            .atTime(event.start() == null ? LocalTime.MIDNIGHT : event.start())
                            .atZone(zone).toInstant();
                    return !startsAt.isBefore(from.minus(1, ChronoUnit.DAYS)) && startsAt.isBefore(to);
                })
                .limit(max)
                .toList();
    }

    @Override
    public synchronized CreatedEvent insertEvent(String accessToken, NewEvent event, ZoneId zone) {
        insertedAt.add(Instant.now());
        insertedEvents.add(event);
        String id = "fake-added-" + UUID.randomUUID();
        return new CreatedEvent(id, "https://calendar.google.com/calendar/event?eid=" + id);
    }

    @Override
    public List<MailSummary> searchMail(String accessToken, String query, int max) {
        Instant now = Instant.now();
        return List.of(
                new MailSummary("fakemail1", "fakethread1", "Ana Costa <ana@example.com>",
                        "Can we move Thursday's call?", now.minus(2, ChronoUnit.HOURS),
                        "Hi, something came up on Thursday morning. Could we talk at 15:00 instead?", true),
                new MailSummary("fakemail2", "fakethread2", "City Gym <hello@gym.example.com>",
                        "Your membership renews on Monday", now.minus(9, ChronoUnit.HOURS),
                        "Your yearly membership renews on Monday. Nothing to do unless you want to change plan.",
                        false))
                .stream().limit(max).toList();
    }

    @Override
    public MailMessage readMail(String accessToken, String messageId) {
        if ("fakemail1".equals(messageId)) {
            return new MailMessage("fakemail1", "fakethread1", "Ana Costa <ana@example.com>", ACCOUNT,
                    "Can we move Thursday's call?", Instant.now().minus(2, ChronoUnit.HOURS),
                    "Hi,\n\nSomething came up on Thursday morning. Could we talk at 15:00 instead?\n\nAna",
                    "<fakemail1@mail.example.com>");
        }
        if ("fakemail2".equals(messageId)) {
            return new MailMessage("fakemail2", "fakethread2", "City Gym <hello@gym.example.com>", ACCOUNT,
                    "Your membership renews on Monday", Instant.now().minus(9, ChronoUnit.HOURS),
                    "Your yearly membership renews on Monday. Nothing to do unless you want to change plan.",
                    "<fakemail2@mail.example.com>");
        }
        throw new GoogleApiException(Kind.NOT_FOUND, "The fake mailbox has no such message");
    }

    @Override
    public String sendMail(String accessToken, OutgoingMail mail) {
        sentMail.add(mail);
        return "fake-sent-" + sentMail.size();
    }

    /** What was added to the calendar since the server started. */
    public List<NewEvent> insertedEvents() {
        return List.copyOf(insertedEvents);
    }

    /** What was sent since the server started. */
    public List<OutgoingMail> sentMail() {
        return List.copyOf(sentMail);
    }

    private static String pack(Set<String> scopes) {
        StringBuilder packed = new StringBuilder();
        packed.append(scopes.contains(GoogleScopes.CALENDAR_EVENTS) ? 'A'
                : scopes.contains(GoogleScopes.CALENDAR_EVENTS_READONLY) ? 'R' : 'O');
        packed.append(scopes.contains(GoogleScopes.GMAIL_SEND) ? 'A'
                : scopes.contains(GoogleScopes.GMAIL_READONLY) ? 'R' : 'O');
        return packed.toString();
    }

    private static Set<String> unpack(String packed) {
        Set<String> scopes = new java.util.LinkedHashSet<>();
        scopes.add(GoogleScopes.OPENID);
        scopes.add(GoogleScopes.EMAIL);
        char calendar = packed.isEmpty() ? 'O' : packed.charAt(0);
        char gmail = packed.length() < 2 ? 'O' : packed.charAt(1);
        if (calendar == 'A') {
            scopes.add(GoogleScopes.CALENDAR_EVENTS);
        } else if (calendar == 'R') {
            scopes.add(GoogleScopes.CALENDAR_EVENTS_READONLY);
        }
        if (gmail == 'A' || gmail == 'R') {
            scopes.add(GoogleScopes.GMAIL_READONLY);
        }
        if (gmail == 'A') {
            scopes.add(GoogleScopes.GMAIL_SEND);
        }
        return scopes;
    }
}
