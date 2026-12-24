package beyou.beyouapp.backend.domain.connections.google;

import java.util.LinkedHashSet;
import java.util.Set;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleSource;

/**
 * Which Google scopes each level asks for, and which levels a set of granted scopes covers.
 *
 * <p>The narrowest scopes that do the job. Calendar is the events of the calendars a person
 * can see and never their calendar list or sharing settings. Gmail reading is
 * {@code gmail.readonly}, a restricted scope at Google: an unverified app may hold it for a
 * hundred people and no more, which is where Beyou stands today. Sending is
 * {@code gmail.send} beside it, since a reply has to read the message it answers.
 */
public final class GoogleScopes {

    public static final String OPENID = "openid";
    public static final String EMAIL = "email";
    public static final String CALENDAR_EVENTS_READONLY = "https://www.googleapis.com/auth/calendar.events.readonly";
    public static final String CALENDAR_EVENTS = "https://www.googleapis.com/auth/calendar.events";
    public static final String CALENDAR_READONLY = "https://www.googleapis.com/auth/calendar.readonly";
    public static final String CALENDAR = "https://www.googleapis.com/auth/calendar";
    public static final String GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly";
    public static final String GMAIL_SEND = "https://www.googleapis.com/auth/gmail.send";
    public static final String GMAIL_MODIFY = "https://www.googleapis.com/auth/gmail.modify";
    public static final String GMAIL_FULL = "https://mail.google.com/";
    /** What Google writes in a token answer for the {@code email} scope. */
    private static final String EMAIL_LONG = "https://www.googleapis.com/auth/userinfo.email";

    private GoogleScopes() {}

    /** The scopes to ask Google for, given the level wanted in each app. */
    public static Set<String> toRequest(ConnectionLevel calendar, ConnectionLevel gmail) {
        Set<String> scopes = new LinkedHashSet<>();
        // The address of the account, so the page can say which one is connected.
        scopes.add(OPENID);
        scopes.add(EMAIL);
        if (calendar == ConnectionLevel.READ) {
            scopes.add(CALENDAR_EVENTS_READONLY);
        } else if (calendar == ConnectionLevel.ACT) {
            scopes.add(CALENDAR_EVENTS);
        }
        if (gmail.atLeast(ConnectionLevel.READ)) {
            scopes.add(GMAIL_READONLY);
        }
        if (gmail == ConnectionLevel.ACT) {
            scopes.add(GMAIL_SEND);
        }
        return scopes;
    }

    /** The highest level the granted scopes cover for one app. */
    public static ConnectionLevel granted(GoogleSource source, Set<String> scopes) {
        if (source == GoogleSource.GOOGLE_CALENDAR) {
            if (scopes.contains(CALENDAR_EVENTS) || scopes.contains(CALENDAR)) {
                return ConnectionLevel.ACT;
            }
            if (scopes.contains(CALENDAR_EVENTS_READONLY) || scopes.contains(CALENDAR_READONLY)) {
                return ConnectionLevel.READ;
            }
            return ConnectionLevel.OFF;
        }
        boolean reads = scopes.contains(GMAIL_READONLY) || scopes.contains(GMAIL_MODIFY)
                || scopes.contains(GMAIL_FULL);
        boolean sends = scopes.contains(GMAIL_SEND) || scopes.contains(GMAIL_FULL);
        if (reads && sends) {
            return ConnectionLevel.ACT;
        }
        return reads ? ConnectionLevel.READ : ConnectionLevel.OFF;
    }

    /** A token answer's {@code scope} field as a set. */
    public static Set<String> parse(String spaceSeparated) {
        Set<String> scopes = new LinkedHashSet<>();
        if (spaceSeparated == null) {
            return scopes;
        }
        for (String scope : spaceSeparated.trim().split("\\s+")) {
            if (!scope.isBlank()) {
                scopes.add(EMAIL_LONG.equals(scope) ? EMAIL : scope);
            }
        }
        return scopes;
    }
}
