package beyou.beyouapp.backend.domain.connections.google;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import beyou.beyouapp.backend.domain.connections.google.GoogleApiException.Kind;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link GoogleApi} over Google's REST endpoints: OAuth, Calendar v3 and Gmail v1.
 *
 * <p>Plain HTTP on purpose, with no Google client library: five endpoints do not earn a
 * dependency tree, and the swap to Google's MCP servers in 2027 replaces this file whole.
 *
 * <p>No answer body is ever logged. A calendar or a mailbox is the most private thing this
 * server touches, and an error body can quote the request. Log lines carry the status and
 * Google's own error reason and nothing else.
 *
 * <p>Short timeouts: these calls sit inside a chat turn or an approval the person is waiting
 * on, and a hanging call would hold that request for as long as it hung.
 */
@Component
@ConditionalOnProperty(name = "connections.google.fake", havingValue = "false", matchIfMissing = true)
@Slf4j
public class GoogleRestApi implements GoogleApi {

    /** A message body past this is cut. Enough for a long letter, small enough for a prompt. */
    public static final int MAIL_BODY_MAX = 6000;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(20);
    private static final String AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";
    private static final String CALENDAR_EVENTS_URL =
            "https://www.googleapis.com/calendar/v3/calendars/primary/events";
    private static final String GMAIL_MESSAGES_URL = "https://gmail.googleapis.com/gmail/v1/users/me/messages";

    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final boolean enabled;
    private final RestClient http;
    private final ObjectMapper mapper;
    private final ExecutorService fanOut = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public GoogleRestApi(@Value("${google.secrets.clientId:}") String clientId,
            @Value("${google.secrets.clientSecret:}") String clientSecret,
            @Value("${frontend.url:}") String frontendUrl,
            @Value("${connections.google.enabled:true}") boolean enabled,
            ObjectMapper mapper) {
        this(clientId, clientSecret, frontendUrl, enabled, mapper,
                RestClient.builder().requestFactory(requestFactory()).build());
    }

    /** For tests, which answer the HTTP calls themselves. */
    GoogleRestApi(String clientId, String clientSecret, String frontendUrl, boolean enabled,
            ObjectMapper mapper, RestClient http) {
        this.clientId = clientId == null ? "" : clientId.trim();
        this.clientSecret = clientSecret == null ? "" : clientSecret.trim();
        // The address the sign-in flow already has registered at Google, used as it is
        // configured. A second address would need a change in the Google Cloud console.
        this.redirectUri = frontendUrl == null ? "" : frontendUrl.trim();
        this.enabled = enabled;
        this.mapper = mapper;
        this.http = http;
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return factory;
    }

    @Override
    public boolean available() {
        return enabled && !clientId.isEmpty() && !clientSecret.isEmpty() && !redirectUri.isEmpty();
    }

    // ---- OAuth ----

    @Override
    public String authUrl(String state, Set<String> scopes, String loginHint) {
        Query query = new Query()
                .add("client_id", clientId)
                .add("redirect_uri", redirectUri)
                .add("response_type", "code")
                .add("scope", String.join(" ", scopes))
                // A refresh token, which is what lets the assistant read later without the person.
                .add("access_type", "offline")
                // Google only hands a refresh token on a consent it shows, so it is always shown.
                .add("prompt", "consent")
                // What was granted before stays granted, so raising one app's level does not
                // quietly drop the other's.
                .add("include_granted_scopes", "true")
                .add("state", state);
        if (loginHint != null && !loginHint.isBlank()) {
            query.add("login_hint", loginHint);
        }
        return query.on(AUTH_URL).toString();
    }

    @Override
    public Grant exchangeCode(String code) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("redirect_uri", redirectUri);
        form.add("grant_type", "authorization_code");
        JsonNode answer = token(form);
        String refreshToken = text(answer, "refresh_token");
        String accessToken = text(answer, "access_token");
        if (refreshToken == null || accessToken == null) {
            throw new GoogleApiException(Kind.FAILED, "Google's token answer carried no refresh token");
        }
        return new Grant(refreshToken, accessToken, answer.path("expires_in").asLong(3600),
                GoogleScopes.parse(text(answer, "scope")), emailOf(text(answer, "id_token")));
    }

    @Override
    public AccessToken refresh(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("refresh_token", refreshToken);
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("grant_type", "refresh_token");
        JsonNode answer = token(form);
        String accessToken = text(answer, "access_token");
        if (accessToken == null) {
            throw new GoogleApiException(Kind.FAILED, "Google's token answer carried no access token");
        }
        return new AccessToken(accessToken, answer.path("expires_in").asLong(3600),
                GoogleScopes.parse(text(answer, "scope")));
    }

    private JsonNode token(MultiValueMap<String, String> form) {
        try {
            String body = http.post().uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(String.class);
            return mapper.readTree(body == null ? "{}" : body);
        } catch (RestClientResponseException e) {
            String reason = oauthError(e.getResponseBodyAsString());
            log.warn("Google token endpoint answered {} ({})", e.getStatusCode().value(), reason);
            // invalid_grant: the refresh token was revoked or expired, or the code was used twice.
            throw new GoogleApiException("invalid_grant".equals(reason) ? Kind.GRANT_REVOKED : Kind.FAILED,
                    "Google refused the token request: " + reason);
        } catch (ResourceAccessException e) {
            throw new GoogleApiException(Kind.FAILED, "Google's token endpoint did not answer", e);
        } catch (RuntimeException e) {
            throw new GoogleApiException(Kind.FAILED, "Google's token answer could not be read", e);
        }
    }

    @Override
    public boolean revoke(String token) {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("token", token);
            http.post().uri(REVOKE_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientResponseException e) {
            // 400 invalid_token: already revoked at Google, which is the state being asked for.
            if (e.getStatusCode().value() == 400) {
                return true;
            }
            log.warn("Google revoke endpoint answered {}", e.getStatusCode().value());
            return false;
        } catch (RuntimeException e) {
            log.warn("Google revoke endpoint did not answer: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    // ---- Calendar ----

    @Override
    public List<CalendarEvent> listEvents(String accessToken, Instant from, Instant to, ZoneId zone, int max) {
        URI uri = new Query()
                .add("timeMin", DateTimeFormatter.ISO_INSTANT.format(from.truncatedTo(ChronoUnit.SECONDS)))
                .add("timeMax", DateTimeFormatter.ISO_INSTANT.format(to.truncatedTo(ChronoUnit.SECONDS)))
                // Each occurrence of a repeating event as its own row, which is what a day looks like.
                .add("singleEvents", "true")
                .add("orderBy", "startTime")
                .add("maxResults", String.valueOf(max))
                .add("timeZone", zone.getId())
                .on(CALENDAR_EVENTS_URL);
        JsonNode answer = get(accessToken, uri, "Calendar");
        List<CalendarEvent> events = new ArrayList<>();
        for (JsonNode item : answer.path("items")) {
            if ("cancelled".equals(text(item, "status"))) {
                continue;
            }
            CalendarEvent event = calendarEvent(item, zone);
            if (event != null) {
                events.add(event);
            }
        }
        return events;
    }

    private static CalendarEvent calendarEvent(JsonNode item, ZoneId zone) {
        JsonNode start = item.path("start");
        JsonNode end = item.path("end");
        LocalDate date;
        LocalTime startTime = null;
        LocalDate endDate;
        LocalTime endTime = null;
        try {
            if (start.hasNonNull("dateTime")) {
                ZonedDateTime startsAt = OffsetDateTime.parse(start.get("dateTime").asString()).atZoneSameInstant(zone);
                date = startsAt.toLocalDate();
                startTime = startsAt.toLocalTime().truncatedTo(ChronoUnit.MINUTES);
                if (end.hasNonNull("dateTime")) {
                    ZonedDateTime endsAt = OffsetDateTime.parse(end.get("dateTime").asString()).atZoneSameInstant(zone);
                    endDate = endsAt.toLocalDate();
                    endTime = endsAt.toLocalTime().truncatedTo(ChronoUnit.MINUTES);
                } else {
                    endDate = date;
                    endTime = startTime;
                }
            } else if (start.hasNonNull("date")) {
                date = LocalDate.parse(start.get("date").asString());
                // Google's all-day end is the day after the last one.
                endDate = end.hasNonNull("date") ? LocalDate.parse(end.get("date").asString()).minusDays(1) : date;
                if (endDate.isBefore(date)) {
                    endDate = date;
                }
            } else {
                return null;
            }
        } catch (RuntimeException e) {
            return null;
        }
        Instant updated = null;
        try {
            if (item.hasNonNull("updated")) {
                updated = OffsetDateTime.parse(item.get("updated").asString()).toInstant();
            }
        } catch (RuntimeException e) {
            // An event without a readable change time still shows; it only cannot count as "new".
        }
        String title = text(item, "summary");
        return new CalendarEvent(text(item, "id"), title == null ? "(no title)" : title, date, startTime,
                endDate, endTime, text(item, "location"), text(item, "description"),
                text(item.path("organizer"), "email"), item.path("attendees").size(),
                text(item, "htmlLink"), updated);
    }

    @Override
    public CreatedEvent insertEvent(String accessToken, NewEvent event, ZoneId zone) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("summary", event.title());
        if (event.description() != null && !event.description().isBlank()) {
            body.put("description", event.description());
        }
        if (event.location() != null && !event.location().isBlank()) {
            body.put("location", event.location());
        }
        if (event.start() == null) {
            body.put("start", Map.of("date", event.date().toString()));
            body.put("end", Map.of("date", event.date().plusDays(1).toString()));
        } else {
            ZonedDateTime startsAt = ZonedDateTime.of(event.date(), event.start(), zone);
            LocalTime endTime = event.end() == null ? event.start().plusHours(1) : event.end();
            ZonedDateTime endsAt = ZonedDateTime.of(event.date(), endTime, zone);
            if (!endsAt.isAfter(startsAt)) {
                // An end before the start means it runs past midnight.
                endsAt = endsAt.plusDays(1);
            }
            body.put("start", Map.of("dateTime", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(startsAt),
                    "timeZone", zone.getId()));
            body.put("end", Map.of("dateTime", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(endsAt),
                    "timeZone", zone.getId()));
        }
        JsonNode answer = post(accessToken, URI.create(CALENDAR_EVENTS_URL), body, "Calendar");
        return new CreatedEvent(text(answer, "id"), text(answer, "htmlLink"));
    }

    // ---- Gmail ----

    @Override
    public List<MailSummary> searchMail(String accessToken, String query, int max) {
        Query search = new Query().add("maxResults", String.valueOf(max));
        if (query != null && !query.isBlank()) {
            search.add("q", query);
        }
        JsonNode answer = get(accessToken, search.on(GMAIL_MESSAGES_URL), "Gmail");
        List<String> ids = new ArrayList<>();
        for (JsonNode message : answer.path("messages")) {
            String id = text(message, "id");
            if (id != null) {
                ids.add(id);
            }
        }
        // The list call returns ids only. The headers come one message at a time, so they are
        // fetched side by side: ten sequential calls would be most of a chat turn's patience.
        List<Callable<MailSummary>> calls = new ArrayList<>();
        for (String id : ids) {
            calls.add(() -> summary(accessToken, id));
        }
        List<MailSummary> summaries = new ArrayList<>();
        try {
            for (Future<MailSummary> future : fanOut.invokeAll(calls)) {
                try {
                    summaries.add(future.get());
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof GoogleApiException google && google.kind() != Kind.NOT_FOUND) {
                        throw google;
                    }
                    // A message deleted between the two calls is left out.
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GoogleApiException(Kind.FAILED, "Interrupted while reading mail");
        }
        return summaries;
    }

    private MailSummary summary(String accessToken, String id) {
        URI uri = new Query()
                .add("format", "metadata")
                .add("metadataHeaders", "From")
                .add("metadataHeaders", "Subject")
                .add("metadataHeaders", "Date")
                .on(GMAIL_MESSAGES_URL + "/" + id);
        JsonNode message = get(accessToken, uri, "Gmail");
        Map<String, String> headers = headers(message.path("payload"));
        boolean unread = false;
        for (JsonNode label : message.path("labelIds")) {
            unread |= "UNREAD".equals(label.asString());
        }
        return new MailSummary(text(message, "id"), text(message, "threadId"), headers.get("from"),
                headers.get("subject"), internalDate(message), text(message, "snippet"), unread);
    }

    @Override
    public MailMessage readMail(String accessToken, String messageId) {
        if (messageId == null || !messageId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new GoogleApiException(Kind.NOT_FOUND, "Not a Gmail message id");
        }
        URI uri = new Query().add("format", "full").on(GMAIL_MESSAGES_URL + "/" + messageId);
        JsonNode message = get(accessToken, uri, "Gmail");
        JsonNode payload = message.path("payload");
        Map<String, String> headers = headers(payload);
        String body = MailText.bodyOf(payload);
        if (body.isEmpty()) {
            String snippet = text(message, "snippet");
            body = snippet == null ? "" : snippet;
        }
        return new MailMessage(text(message, "id"), text(message, "threadId"), headers.get("from"),
                headers.get("to"), headers.get("subject"), internalDate(message),
                MailText.cut(body, MAIL_BODY_MAX), headers.get("message-id"));
    }

    @Override
    public String sendMail(String accessToken, OutgoingMail mail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("raw", Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MailText.rfc822(mail).getBytes(StandardCharsets.UTF_8)));
        if (mail.threadId() != null && !mail.threadId().isBlank()) {
            body.put("threadId", mail.threadId());
        }
        JsonNode answer = post(accessToken, URI.create(GMAIL_MESSAGES_URL + "/send"), body, "Gmail");
        return text(answer, "id");
    }

    private static Map<String, String> headers(JsonNode payload) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (JsonNode header : payload.path("headers")) {
            String name = text(header, "name");
            String value = text(header, "value");
            if (name != null && value != null) {
                headers.putIfAbsent(name.toLowerCase(java.util.Locale.ROOT), value);
            }
        }
        return headers;
    }

    private static Instant internalDate(JsonNode message) {
        try {
            return Instant.ofEpochMilli(Long.parseLong(message.path("internalDate").asString()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- the calls themselves ----

    private JsonNode get(String accessToken, URI uri, String api) {
        return call(api, () -> http.get().uri(uri)
                .headers(h -> h.setBearerAuth(accessToken))
                .retrieve()
                .body(String.class));
    }

    private JsonNode post(String accessToken, URI uri, Object body, String api) {
        return call(api, () -> http.post().uri(uri)
                .headers(h -> h.setBearerAuth(accessToken))
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapper.writeValueAsString(body))
                .retrieve()
                .body(String.class));
    }

    private JsonNode call(String api, Callable<String> request) {
        try {
            String body = request.call();
            return mapper.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (RestClientResponseException e) {
            throw failure(api, e);
        } catch (ResourceAccessException e) {
            log.warn("Google {} did not answer: {}", api, e.getClass().getSimpleName());
            throw new GoogleApiException(Kind.FAILED, "Google " + api + " did not answer", e);
        } catch (GoogleApiException e) {
            throw e;
        } catch (Exception e) {
            throw new GoogleApiException(Kind.FAILED, "Google " + api + " answered something unreadable", e);
        }
    }

    /**
     * Sorts a refusal by what can be done about it. Google's error body names a reason; the
     * ones read here are the documented ones for a disabled API and for a token that does not
     * cover the call.
     */
    private GoogleApiException failure(String api, RestClientResponseException e) {
        int status = e.getStatusCode().value();
        String reasons = apiReasons(e.getResponseBodyAsString());
        log.warn("Google {} answered {} ({})", api, status, reasons);
        if (status == 401) {
            return new GoogleApiException(Kind.GRANT_REVOKED, "Google no longer accepts this account's token");
        }
        if (status == 403 && (reasons.contains("accessNotConfigured") || reasons.contains("SERVICE_DISABLED"))) {
            return new GoogleApiException(Kind.API_DISABLED,
                    "The " + api + " API is switched off in Beyou's Google Cloud project");
        }
        if (status == 403 && (reasons.contains("insufficientPermissions")
                || reasons.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT"))) {
            return new GoogleApiException(Kind.INSUFFICIENT_SCOPE, "The person has not granted Beyou this access");
        }
        if (status == 404) {
            return new GoogleApiException(Kind.NOT_FOUND, "Google " + api + " has no such item");
        }
        return new GoogleApiException(Kind.FAILED, "Google " + api + " answered " + status);
    }

    /** Every reason the error body names, joined. Never the message, which can quote the request. */
    private String apiReasons(String body) {
        try {
            JsonNode error = mapper.readTree(body == null || body.isBlank() ? "{}" : body).path("error");
            List<String> reasons = new ArrayList<>();
            String status = text(error, "status");
            if (status != null) {
                reasons.add(status);
            }
            for (JsonNode item : error.path("errors")) {
                String reason = text(item, "reason");
                if (reason != null) {
                    reasons.add(reason);
                }
            }
            for (JsonNode detail : error.path("details")) {
                String reason = text(detail, "reason");
                if (reason != null) {
                    reasons.add(reason);
                }
            }
            return String.join(",", reasons);
        } catch (RuntimeException e) {
            return "";
        }
    }

    private String oauthError(String body) {
        try {
            String error = text(mapper.readTree(body == null || body.isBlank() ? "{}" : body), "error");
            return error == null ? "unknown" : error;
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    /**
     * The address inside the ID token that came with the tokens. Read without checking the
     * signature: it arrived in the body of a TLS answer from Google's own token endpoint,
     * which is the case the OpenID Connect specification allows to skip it.
     */
    private String emailOf(String idToken) {
        if (idToken == null) {
            return null;
        }
        String[] parts = idToken.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            JsonNode claims = mapper.readTree(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
            return text(claims, "email");
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
    }

    /**
     * A query string with every value percent-encoded. Built by hand because a Gmail search
     * may hold braces, which a URI template would read as a variable, and a plus sign, which a
     * lenient encoder would let through as a space.
     */
    private static final class Query {
        private final StringBuilder text = new StringBuilder();

        Query add(String name, String value) {
            text.append(text.length() == 0 ? '?' : '&')
                    .append(name)
                    .append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"));
            return this;
        }

        URI on(String base) {
            return URI.create(base + text);
        }
    }
}
