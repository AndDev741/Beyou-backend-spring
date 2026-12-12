package beyou.beyouapp.backend.notification.push;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends through Firebase Cloud Messaging's HTTP v1 API, by hand over the JDK client.
 *
 * <p>The server proves who it is with a service account: a JSON document from the Firebase
 * console holding a project id, an address and an RSA key. It signs a short JWT with that key,
 * trades it at Google's token endpoint for an access token good for an hour, and sends each
 * message with that token. The access token is kept in memory until five minutes before it
 * ends.
 *
 * <p>With no service account given ({@code push.fcm.service-account} empty, the default) the
 * bean exists and {@link #available()} is false: the app boots, the phone is told there is no
 * push here and nothing is ever sent.
 *
 * <p>Nothing of a message is logged, and neither is a phone's token or any part of the key.
 */
@Component
@ConditionalOnProperty(name = "push.fake", havingValue = "false", matchIfMissing = true)
@Slf4j
public class FcmPushSender implements PushSender {

    static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    static final String GRANT = "urn:ietf:params:oauth:grant-type:jwt-bearer";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration ASSERTION_TTL = Duration.ofMinutes(10);
    /** A token this close to its end is replaced before it is used. */
    private static final Duration TOKEN_MARGIN = Duration.ofMinutes(5);

    /** What the service account document gave, or null when there is none to use. */
    private record Account(String projectId, String clientEmail, RSAPrivateKey key) {}

    private record AccessToken(String value, Instant until) {}

    private final Account account;
    private final String sendUrl;
    private final String tokenUrl;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private Clock clock = Clock.systemUTC();

    private volatile AccessToken accessToken;

    @Autowired
    public FcmPushSender(@Value("${push.fcm.service-account:}") String serviceAccount,
            @Value("${push.fcm.url:https://fcm.googleapis.com}") String fcmUrl,
            @Value("${push.fcm.token-url:https://oauth2.googleapis.com/token}") String tokenUrl,
            ObjectMapper mapper) {
        this.mapper = mapper;
        this.tokenUrl = tokenUrl.strip();
        this.account = read(serviceAccount);
        this.sendUrl = account == null ? null
                : stripSlash(fcmUrl.strip()) + "/v1/projects/"
                        + URLEncoder.encode(account.projectId(), StandardCharsets.UTF_8) + "/messages:send";
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        if (account == null) {
            log.info("Phone push is off: no Firebase service account was given to this server");
        } else {
            log.info("Phone push goes through Firebase project {}", account.projectId());
        }
    }

    @Override
    public boolean available() {
        return account != null;
    }

    @Override
    public Result send(Message message) {
        if (account == null || message == null || message.token() == null || message.token().isBlank()) {
            return Result.FAILED;
        }
        try {
            String body = mapper.writeValueAsString(payload(message));
            HttpResponse<String> answer = post(body, token(false));
            if (answer.statusCode() == 401) {
                // The cached access token was refused. One fresh one, one more try.
                answer = post(body, token(true));
            }
            return read(answer);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.FAILED;
        } catch (Exception e) {
            // The class only: a message could quote the request, and the request holds a token.
            log.warn("A push could not be sent: {}", e.getClass().getSimpleName());
            return Result.FAILED;
        }
    }

    /** The message as Firebase's v1 API reads it. Package-private for the test. */
    Map<String, Object> payload(Message message) {
        Map<String, Object> notification = new LinkedHashMap<>();
        notification.put("title", message.title());
        notification.put("body", message.body());

        Map<String, Object> android = new LinkedHashMap<>();
        android.put("priority", "HIGH");
        if (message.channel() != null && !message.channel().isBlank()) {
            android.put("notification", Map.of("channel_id", message.channel()));
        }

        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("token", message.token());
        inner.put("notification", notification);
        if (message.data() != null && !message.data().isEmpty()) {
            inner.put("data", message.data());
        }
        inner.put("android", android);
        return Map.of("message", inner);
    }

    private HttpResponse<String> post(String body, String bearer) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(sendUrl))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private Result read(HttpResponse<String> answer) {
        int status = answer.statusCode();
        if (status >= 200 && status < 300) {
            return Result.SENT;
        }
        String code = "";
        String said = "";
        try {
            JsonNode error = mapper.readTree(answer.body()).path("error");
            said = error.path("message").asString("");
            for (JsonNode detail : error.path("details")) {
                String found = detail.path("errorCode").asString("");
                if (!found.isEmpty()) {
                    code = found;
                }
            }
        } catch (Exception e) {
            // Not JSON. The status alone decides.
        }
        boolean gone = status == 404
                || "UNREGISTERED".equals(code)
                || "SENDER_ID_MISMATCH".equals(code)
                // A token Firebase cannot parse at all. Any other bad argument is this server's
                // own doing and must not cost somebody their registration.
                || (status == 400 && said.toLowerCase(java.util.Locale.ROOT).contains("registration token"));
        if (gone) {
            return Result.GONE;
        }
        log.warn("Firebase refused a push: status {} code {}", status, code.isEmpty() ? "-" : code);
        return Result.FAILED;
    }

    private String token(boolean fresh) throws Exception {
        AccessToken held = accessToken;
        Instant now = clock.instant();
        if (!fresh && held != null && held.until().minus(TOKEN_MARGIN).isAfter(now)) {
            return held.value();
        }
        synchronized (this) {
            held = accessToken;
            if (!fresh && held != null && held.until().minus(TOKEN_MARGIN).isAfter(now)) {
                return held.value();
            }
            String assertion = JWT.create()
                    .withIssuer(account.clientEmail())
                    .withClaim("scope", SCOPE)
                    .withAudience(tokenUrl)
                    .withIssuedAt(Date.from(now))
                    .withExpiresAt(Date.from(now.plus(ASSERTION_TTL)))
                    .sign(Algorithm.RSA256(null, account.key()));
            String form = "grant_type=" + URLEncoder.encode(GRANT, StandardCharsets.UTF_8)
                    + "&assertion=" + URLEncoder.encode(assertion, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> answer = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (answer.statusCode() != 200) {
                throw new IllegalStateException("Google refused the service account: status " + answer.statusCode());
            }
            JsonNode json = mapper.readTree(answer.body());
            String value = json.path("access_token").asString("");
            if (value.isEmpty()) {
                throw new IllegalStateException("Google answered without an access token");
            }
            long seconds = Math.max(60, Math.min(json.path("expires_in").asLong(3600), 3600));
            AccessToken made = new AccessToken(value, now.plusSeconds(seconds));
            accessToken = made;
            return made.value();
        }
    }

    /**
     * Reads the service account document. It may be given as the JSON itself or as its Base64,
     * since some secret stores dislike quotes and line breaks in a value.
     *
     * @return null when nothing was given or it cannot be used, with a log line that names the
     *         reason and nothing of the content
     */
    private Account read(String given) {
        if (given == null || given.isBlank()) {
            return null;
        }
        String text = given.strip();
        try {
            if (!text.startsWith("{")) {
                text = new String(Base64.getMimeDecoder().decode(text), StandardCharsets.UTF_8).strip();
            }
            JsonNode json = mapper.readTree(text);
            String projectId = json.path("project_id").asString("").strip();
            String clientEmail = json.path("client_email").asString("").strip();
            String pem = json.path("private_key").asString("");
            if (projectId.isEmpty() || clientEmail.isEmpty() || pem.isBlank()) {
                log.error("FCM_SERVICE_ACCOUNT_JSON lacks project_id, client_email or private_key. Phone push stays off");
                return null;
            }
            String der = pem.replace("\\n", "\n")
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            RSAPrivateKey key = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(der)));
            return new Account(projectId, clientEmail, key);
        } catch (Exception e) {
            // The class only: the message of a parse error can quote the document.
            log.error("FCM_SERVICE_ACCOUNT_JSON is not a usable service account ({}). Phone push stays off",
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** For the tests, which move time past an access token's end. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    private static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
