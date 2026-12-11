package beyou.beyouapp.backend.domain.connections.google;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import beyou.beyouapp.backend.domain.connections.google.GoogleApi.CalendarEvent;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.Grant;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.MailMessage;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.MailSummary;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.NewEvent;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi.OutgoingMail;
import beyou.beyouapp.backend.domain.connections.google.GoogleApiException.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The one class that talks to Google, against answers shaped like the ones Google documents.
 * Nothing here reaches the network. What it cannot prove is that Google still answers this
 * way; the first real connection does that.
 */
class GoogleRestApiTest {

    private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");
    private static final String EVENTS = "https://www.googleapis.com/calendar/v3/calendars/primary/events";
    private static final String MESSAGES = "https://gmail.googleapis.com/gmail/v1/users/me/messages";

    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer server;
    private GoogleRestApi google;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        google = new GoogleRestApi("client-id", "client-secret", "https://app.example.com/", true, mapper,
                builder.build());
    }

    // ---- the consent screen ----

    @Test
    @DisplayName("the consent address asks for offline access, always shows consent, and encodes every value")
    void authUrl() {
        String url = google.authUrl("gconn.w.abc", Set.of(GoogleScopes.OPENID, GoogleScopes.GMAIL_READONLY),
                "person+tag@example.com");

        assertThat(url).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
                .contains("client_id=client-id")
                .contains("redirect_uri=https%3A%2F%2Fapp.example.com%2F")
                .contains("response_type=code")
                .contains("access_type=offline")
                .contains("prompt=consent")
                .contains("include_granted_scopes=true")
                .contains("state=gconn.w.abc")
                .contains("login_hint=person%2Btag%40example.com")
                .contains("https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fgmail.readonly")
                .doesNotContain(" ");
    }

    @Test
    @DisplayName("without a client secret or with the switch off, connecting is not offered")
    void availability() {
        RestClient http = RestClient.builder().build();
        assertThat(google.available()).isTrue();
        assertThat(new GoogleRestApi("id", "", "https://app.example.com/", true, mapper, http).available()).isFalse();
        assertThat(new GoogleRestApi("id", "secret", "https://app.example.com/", false, mapper, http).available()).isFalse();
        assertThat(new GoogleRestApi("id", "secret", "", true, mapper, http).available()).isFalse();
    }

    // ---- tokens ----

    @Test
    @DisplayName("a code becomes a grant: both tokens, the scopes Google gave and the account's address")
    void exchangeCode() {
        String idToken = "header." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"email\":\"person@example.com\",\"sub\":\"1\"}".getBytes(StandardCharsets.UTF_8)) + ".sig";
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(Matchers.allOf(
                        Matchers.containsString("grant_type=authorization_code"),
                        Matchers.containsString("code=the-code"),
                        Matchers.containsString("redirect_uri=https%3A%2F%2Fapp.example.com%2F"))))
                .andRespond(withSuccess("""
                        {"access_token":"at","expires_in":3599,"refresh_token":"rt","token_type":"Bearer",
                         "scope":"openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/calendar.events",
                         "id_token":"%s"}""".formatted(idToken), MediaType.APPLICATION_JSON));

        Grant grant = google.exchangeCode("the-code");

        assertThat(grant.refreshToken()).isEqualTo("rt");
        assertThat(grant.accessToken()).isEqualTo("at");
        assertThat(grant.expiresInSeconds()).isEqualTo(3599);
        assertThat(grant.scopes()).containsExactly(GoogleScopes.OPENID, GoogleScopes.EMAIL, GoogleScopes.CALENDAR_EVENTS);
        assertThat(grant.email()).isEqualTo("person@example.com");
        server.verify();
    }

    @Test
    @DisplayName("an answer with no refresh token is a failure, since nothing could be read later")
    void aCodeWithoutARefreshTokenFails() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withSuccess("{\"access_token\":\"at\",\"expires_in\":3599}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> google.exchangeCode("the-code"))
                .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));
    }

    @Test
    @DisplayName("invalid_grant on a refresh means the person took the access back")
    void aRevokedGrantIsRecognised() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_grant\",\"error_description\":\"Token has been expired or revoked.\"}"));

        assertThatThrownBy(() -> google.refresh("rt"))
                .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo(Kind.GRANT_REVOKED));
    }

    @Test
    @DisplayName("any other refusal of a refresh is a failure that leaves the connection alone")
    void anotherTokenErrorIsNotARevocation() {
        server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("upstream"));

        assertThatThrownBy(() -> google.refresh("rt"))
                .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));
    }

    // ---- calendar ----

    @Test
    @DisplayName("events are read in the person's own zone: a timed one, a whole day, and a cancelled one left out")
    void listEvents() {
        server.expect(request -> {
            assertThat(request.getURI().toString()).startsWith(EVENTS + "?");
            assertThat(request.getURI().getRawQuery())
                    .contains("singleEvents=true", "orderBy=startTime", "maxResults=40",
                            "timeMin=2026-12-10T00%3A00%3A00Z", "timeZone=Europe%2FLisbon");
        })
                .andExpect(header("Authorization", "Bearer at"))
                .andRespond(withSuccess("""
                        {"items":[
                          {"id":"e1","status":"confirmed","summary":"Team sync","htmlLink":"https://calendar.google.com/e1",
                           "updated":"2026-12-09T08:00:00.000Z","location":"Room 2",
                           "organizer":{"email":"lead@example.com"},"attendees":[{"email":"a@example.com"},{"email":"b@example.com"}],
                           "start":{"dateTime":"2026-12-10T11:00:00+01:00"},"end":{"dateTime":"2026-12-10T11:30:00+01:00"}},
                          {"id":"e2","status":"confirmed","summary":"Holiday",
                           "start":{"date":"2026-12-11"},"end":{"date":"2026-12-13"}},
                          {"id":"e3","status":"cancelled","start":{"dateTime":"2026-12-10T15:00:00Z"},"end":{"dateTime":"2026-12-10T16:00:00Z"}},
                          {"id":"e4","status":"confirmed","start":{"dateTime":"2026-12-10T18:00:00Z"},"end":{"dateTime":"2026-12-10T19:00:00Z"}}
                        ]}""", MediaType.APPLICATION_JSON));

        List<CalendarEvent> events = google.listEvents("at", Instant.parse("2026-12-10T00:00:00Z"),
                Instant.parse("2026-12-13T00:00:00Z"), LISBON, 40);

        assertThat(events).extracting(CalendarEvent::id).containsExactly("e1", "e2", "e4");
        CalendarEvent sync = events.get(0);
        // 11:00 at +01:00 is 10:00 in Lisbon in December.
        assertThat(sync.date()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(sync.start()).isEqualTo(LocalTime.of(10, 0));
        assertThat(sync.end()).isEqualTo(LocalTime.of(10, 30));
        assertThat(sync.title()).isEqualTo("Team sync");
        assertThat(sync.location()).isEqualTo("Room 2");
        assertThat(sync.organizer()).isEqualTo("lead@example.com");
        assertThat(sync.attendees()).isEqualTo(2);
        assertThat(sync.updated()).isEqualTo(Instant.parse("2026-12-09T08:00:00Z"));
        CalendarEvent holiday = events.get(1);
        assertThat(holiday.allDay()).isTrue();
        // Google's end of a whole-day event is the day after its last day.
        assertThat(holiday.endDate()).isEqualTo(LocalDate.of(2026, 12, 12));
        assertThat(events.get(2).title()).isEqualTo("(no title)");
    }

    @Test
    @DisplayName("a new event is sent with its zone, and a whole-day one with Google's exclusive end")
    void insertEvent() {
        server.expect(requestTo(EVENTS)).andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    JsonNode body = mapper.readTree(request.getBody().toString());
                    assertThat(body.path("summary").asString()).isEqualTo("Dentist");
                    assertThat(body.path("location").asString()).isEqualTo("Main street 12");
                    assertThat(body.path("start").path("dateTime").asString()).isEqualTo("2026-12-14T18:00:00Z");
                    assertThat(body.path("end").path("dateTime").asString()).isEqualTo("2026-12-14T19:00:00Z");
                    assertThat(body.path("start").path("timeZone").asString()).isEqualTo("Europe/Lisbon");
                    assertThat(body.has("description")).isFalse();
                })
                .andRespond(withSuccess("{\"id\":\"new1\",\"htmlLink\":\"https://calendar.google.com/new1\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(EVENTS)).andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    JsonNode body = mapper.readTree(request.getBody().toString());
                    assertThat(body.path("start").path("date").asString()).isEqualTo("2026-12-14");
                    assertThat(body.path("end").path("date").asString()).isEqualTo("2026-12-15");
                })
                .andRespond(withSuccess("{\"id\":\"new2\"}", MediaType.APPLICATION_JSON));

        assertThat(google.insertEvent("at", new NewEvent("Dentist", LocalDate.of(2026, 12, 14), LocalTime.of(18, 0),
                LocalTime.of(19, 0), " ", "Main street 12"), LISBON).link()).isEqualTo("https://calendar.google.com/new1");
        assertThat(google.insertEvent("at", new NewEvent("Day off", LocalDate.of(2026, 12, 14), null, null, null,
                null), LISBON).id()).isEqualTo("new2");
        server.verify();
    }

    // ---- what Google refuses, sorted by what can be done about it ----

    @Test
    @DisplayName("an API never enabled in the Google Cloud project is told apart from everything else")
    void aDisabledApiIsRecognised() {
        server.expect(request -> assertThat(request.getURI().toString()).startsWith(MESSAGES))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body("""
                        {"error":{"code":403,"message":"Gmail API has not been used in project 1 before or it is disabled.",
                          "errors":[{"message":"...","domain":"usageLimits","reason":"accessNotConfigured"}],
                          "status":"PERMISSION_DENIED",
                          "details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"SERVICE_DISABLED","domain":"googleapis.com"}]}}"""));

        assertThatThrownBy(() -> google.searchMail("at", null, 5))
                .isInstanceOfSatisfying(GoogleApiException.class, e -> assertThat(e.kind()).isEqualTo(Kind.API_DISABLED));
    }

    @Test
    @DisplayName("a token that does not cover the call is a missing consent, not a broken connection")
    void insufficientScopeIsRecognised() {
        server.expect(request -> assertThat(request.getURI().toString()).startsWith(EVENTS))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body("""
                        {"error":{"code":403,"message":"Request had insufficient authentication scopes.",
                          "errors":[{"message":"Insufficient Permission","domain":"global","reason":"insufficientPermissions"}],
                          "status":"PERMISSION_DENIED",
                          "details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}"""));

        assertThatThrownBy(() -> google.listEvents("at", Instant.now(), Instant.now().plusSeconds(60), LISBON, 5))
                .isInstanceOfSatisfying(GoogleApiException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.INSUFFICIENT_SCOPE));
    }

    @Test
    @DisplayName("401 is a token Google no longer takes, 404 a missing item, and anything else a plain failure")
    void theOtherRefusals() {
        server.expect(requestTo(MESSAGES + "/gone1?format=full")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(MESSAGES + "/old1?format=full")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(MESSAGES + "/boom1?format=full")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo(MESSAGES + "/quota1?format=full"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"errors\":[{\"reason\":\"rateLimitExceeded\"}],\"status\":\"RESOURCE_EXHAUSTED\"}}"));

        assertThat(kindOf(() -> google.readMail("at", "gone1"))).isEqualTo(Kind.NOT_FOUND);
        assertThat(kindOf(() -> google.readMail("at", "old1"))).isEqualTo(Kind.GRANT_REVOKED);
        assertThat(kindOf(() -> google.readMail("at", "boom1"))).isEqualTo(Kind.FAILED);
        assertThat(kindOf(() -> google.readMail("at", "quota1"))).isEqualTo(Kind.FAILED);
    }

    @Test
    @DisplayName("an id that could not be a Gmail id never becomes part of an address")
    void aStrangeMessageIdIsNotSent() {
        assertThat(kindOf(() -> google.readMail("at", "../../drafts"))).isEqualTo(Kind.NOT_FOUND);
        assertThat(kindOf(() -> google.readMail("at", "a?b=c"))).isEqualTo(Kind.NOT_FOUND);
        server.verify();
    }

    // ---- mail ----

    @Test
    @DisplayName("a search keeps braces and plus signs as the person typed them, then reads each message's headers")
    void searchMail() {
        server.expect(request -> assertThat(request.getURI().getRawQuery())
                        .isEqualTo("maxResults=5&q=%7Bfrom%3Aana%20from%3Arui%7D%20a%2Bb"))
                .andRespond(withSuccess("{\"messages\":[{\"id\":\"m1\",\"threadId\":\"t1\"},{\"id\":\"m2\",\"threadId\":\"t2\"}]}",
                        MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(request.getURI().toString()).startsWith(MESSAGES + "/m1?format=metadata"))
                .andRespond(withSuccess("""
                        {"id":"m1","threadId":"t1","labelIds":["INBOX","UNREAD"],"snippet":"Could we talk at 15:00?",
                         "internalDate":"1796904000000",
                         "payload":{"headers":[{"name":"From","value":"Ana Costa <ana@example.com>"},
                                               {"name":"Subject","value":"Thursday"}]}}""", MediaType.APPLICATION_JSON));
        // Deleted between the two calls: left out, and the search still answers.
        server.expect(request -> assertThat(request.getURI().toString()).startsWith(MESSAGES + "/m2?format=metadata"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        List<MailSummary> found = google.searchMail("at", "{from:ana from:rui} a+b", 5);

        assertThat(found).hasSize(1);
        MailSummary first = found.get(0);
        assertThat(first.id()).isEqualTo("m1");
        assertThat(first.from()).isEqualTo("Ana Costa <ana@example.com>");
        assertThat(first.subject()).isEqualTo("Thursday");
        assertThat(first.unread()).isTrue();
        assertThat(first.date()).isEqualTo(Instant.ofEpochMilli(1796904000000L));
        assertThat(first.snippet()).isEqualTo("Could we talk at 15:00?");
    }

    @Test
    @DisplayName("a message is read as plain text with the header a reply needs")
    void readMail() {
        String body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("Hi,\r\nCould we talk at 15:00?".getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo(MESSAGES + "/m1?format=full")).andRespond(withSuccess("""
                {"id":"m1","threadId":"t1","internalDate":"1796904000000","snippet":"Hi",
                 "payload":{"mimeType":"text/plain","body":{"data":"%s"},
                   "headers":[{"name":"From","value":"Ana <ana@example.com>"},{"name":"To","value":"me@example.com"},
                              {"name":"Subject","value":"Thursday"},{"name":"Message-ID","value":"<abc@mail.example.com>"}]}}
                """.formatted(body), MediaType.APPLICATION_JSON));

        MailMessage message = google.readMail("at", "m1");

        assertThat(message.body()).isEqualTo("Hi,\nCould we talk at 15:00?");
        assertThat(message.threadId()).isEqualTo("t1");
        assertThat(message.messageIdHeader()).isEqualTo("<abc@mail.example.com>");
        assertThat(message.from()).isEqualTo("Ana <ana@example.com>");
    }

    @Test
    @DisplayName("a reply goes out in its thread as one base64url RFC 822 message")
    void sendMail() {
        server.expect(requestTo(MESSAGES + "/send")).andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    JsonNode sent = mapper.readTree(request.getBody().toString());
                    assertThat(sent.path("threadId").asString()).isEqualTo("t1");
                    String raw = new String(Base64.getUrlDecoder().decode(sent.path("raw").asString()), StandardCharsets.UTF_8);
                    assertThat(raw).contains("To: ana@example.com\r\n", "Subject: Re: Thursday\r\n",
                            "In-Reply-To: <abc@mail.example.com>\r\n");
                })
                .andRespond(withSuccess("{\"id\":\"sent1\",\"threadId\":\"t1\"}", MediaType.APPLICATION_JSON));

        assertThat(google.sendMail("at", new OutgoingMail(List.of("ana@example.com"), "Re: Thursday",
                "15:00 works.", "t1", "<abc@mail.example.com>"))).isEqualTo("sent1");
        server.verify();
    }

    private static Kind kindOf(Runnable call) {
        try {
            call.run();
        } catch (GoogleApiException e) {
            return e.kind();
        }
        throw new AssertionError("Google was expected to refuse");
    }
}
