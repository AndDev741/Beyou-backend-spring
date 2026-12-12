package beyou.beyouapp.backend.notification.push;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import beyou.beyouapp.backend.notification.push.PushSender.Message;
import beyou.beyouapp.backend.notification.push.PushSender.Result;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The Firebase client against a local server that plays Google's token endpoint and the
 * send endpoint: what it signs, what it sends, how long it keeps an access token, and how it
 * reads each refusal.
 */
class FcmPushSenderTest {

    private static final String PHONE = "fcm-token-of-a-phone";

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> assertions = new ArrayList<>();
    private final List<String> bearers = new ArrayList<>();
    private final List<JsonNode> messages = new ArrayList<>();
    private final AtomicInteger tokensIssued = new AtomicInteger();

    private HttpServer google;
    private KeyPair keys;
    private volatile int sendStatus = 200;
    private volatile String sendBody = "{\"name\":\"projects/beyou-test/messages/1\"}";
    private volatile int tokenStatus = 200;
    /** The send endpoint refuses this many requests with 401 before it behaves. */
    private final AtomicInteger unauthorizedFirst = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();

        google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        google.createContext("/token", exchange -> {
            String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            for (String pair : form.split("&")) {
                if (pair.startsWith("assertion=")) {
                    assertions.add(URLDecoder.decode(pair.substring("assertion=".length()), StandardCharsets.UTF_8));
                }
            }
            answer(exchange, tokenStatus, "{\"access_token\":\"access-" + tokensIssued.incrementAndGet()
                    + "\",\"expires_in\":3600,\"token_type\":\"Bearer\"}");
        });
        google.createContext("/v1/projects/beyou-test/messages:send", exchange -> {
            bearers.add(exchange.getRequestHeaders().getFirst("Authorization"));
            messages.add(mapper.readTree(exchange.getRequestBody().readAllBytes()));
            if (unauthorizedFirst.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                answer(exchange, 401, "{\"error\":{\"code\":401,\"status\":\"UNAUTHENTICATED\"}}");
                return;
            }
            answer(exchange, sendStatus, sendBody);
        });
        google.start();
    }

    @AfterEach
    void stop() {
        google.stop(0);
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private String base() {
        return "http://127.0.0.1:" + google.getAddress().getPort();
    }

    private String serviceAccount() {
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(keys.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        return mapper.writeValueAsString(Map.of(
                "type", "service_account",
                "project_id", "beyou-test",
                "client_email", "push@beyou-test.iam.gserviceaccount.com",
                "private_key", pem));
    }

    private FcmPushSender sender(String account) {
        return new FcmPushSender(account, base(), base() + "/token", mapper);
    }

    private static Message note() {
        return new Message(PHONE, "Beyou", "The assistant left you a note.", Map.of("kind", "ASSISTANT_NOTE"),
                "assistant");
    }

    private static String fcmError(int code, String status, String errorCode, String message) {
        return "{\"error\":{\"code\":" + code + ",\"message\":\"" + message + "\",\"status\":\"" + status
                + "\",\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\""
                + errorCode + "\"}]}}";
    }

    @Test
    @DisplayName("with no service account the sender exists, says it cannot send and calls nobody")
    void noServiceAccount() {
        for (String given : new String[] {"", "   ", "not json at all", "{\"project_id\":\"p\"}",
                "{\"project_id\":\"p\",\"client_email\":\"a@b\",\"private_key\":\"not a key\"}"}) {
            FcmPushSender sender = sender(given);

            assertThat(sender.available()).isFalse();
            assertThat(sender.send(note())).isEqualTo(Result.FAILED);
        }
        assertThat(assertions).isEmpty();
        assertThat(messages).isEmpty();
    }

    @Test
    @DisplayName("it signs in as the service account and sends the message Firebase's v1 API reads")
    void sends() throws Exception {
        FcmPushSender sender = sender(serviceAccount());

        assertThat(sender.available()).isTrue();
        assertThat(sender.send(note())).isEqualTo(Result.SENT);

        DecodedJWT assertion = JWT.require(Algorithm.RSA256((RSAPublicKey) keys.getPublic(), null)).build()
                .verify(assertions.get(0));
        assertThat(assertion.getIssuer()).isEqualTo("push@beyou-test.iam.gserviceaccount.com");
        assertThat(assertion.getAudience()).containsExactly(base() + "/token");
        assertThat(assertion.getClaim("scope").asString()).isEqualTo(FcmPushSender.SCOPE);
        assertThat(Duration.between(assertion.getIssuedAtAsInstant(), assertion.getExpiresAtAsInstant()))
                .isLessThanOrEqualTo(Duration.ofHours(1));

        assertThat(bearers).containsExactly("Bearer access-1");
        JsonNode message = messages.get(0).path("message");
        assertThat(message.path("token").asString()).isEqualTo(PHONE);
        assertThat(message.path("notification").path("title").asString()).isEqualTo("Beyou");
        assertThat(message.path("notification").path("body").asString()).isEqualTo("The assistant left you a note.");
        assertThat(message.path("data").path("kind").asString()).isEqualTo("ASSISTANT_NOTE");
        assertThat(message.path("android").path("priority").asString()).isEqualTo("HIGH");
        assertThat(message.path("android").path("notification").path("channel_id").asString()).isEqualTo("assistant");
    }

    @Test
    @DisplayName("the service account may be given as Base64, for a secret store that dislikes quotes")
    void base64() {
        String encoded = Base64.getEncoder().encodeToString(serviceAccount().getBytes(StandardCharsets.UTF_8));

        assertThat(sender(encoded).send(note())).isEqualTo(Result.SENT);
    }

    @Test
    @DisplayName("an access token is asked for once and used until shortly before it ends")
    void keepsTheAccessToken() {
        FcmPushSender sender = sender(serviceAccount());

        sender.send(note());
        sender.send(note());
        assertThat(tokensIssued).hasValue(1);

        sender.setClock(Clock.fixed(Instant.now().plus(Duration.ofMinutes(56)), ZoneOffset.UTC));
        sender.send(note());

        assertThat(tokensIssued).hasValue(2);
        assertThat(bearers).containsExactly("Bearer access-1", "Bearer access-1", "Bearer access-2");
    }

    @Test
    @DisplayName("a refused access token is replaced once and the message sent again")
    void aRefusedAccessToken() {
        FcmPushSender sender = sender(serviceAccount());
        sender.send(note());
        unauthorizedFirst.set(1);

        assertThat(sender.send(note())).isEqualTo(Result.SENT);

        assertThat(bearers).containsExactly("Bearer access-1", "Bearer access-1", "Bearer access-2");
    }

    @Test
    @DisplayName("a token whose app is gone, or that belongs to another project, or that is no token, reads as gone")
    void gone() {
        FcmPushSender sender = sender(serviceAccount());

        sendStatus = 404;
        sendBody = fcmError(404, "NOT_FOUND", "UNREGISTERED", "Requested entity was not found.");
        assertThat(sender.send(note())).isEqualTo(Result.GONE);

        sendStatus = 403;
        sendBody = fcmError(403, "PERMISSION_DENIED", "SENDER_ID_MISMATCH", "SenderId mismatch");
        assertThat(sender.send(note())).isEqualTo(Result.GONE);

        sendStatus = 400;
        sendBody = fcmError(400, "INVALID_ARGUMENT", "INVALID_ARGUMENT",
                "The registration token is not a valid FCM registration token");
        assertThat(sender.send(note())).isEqualTo(Result.GONE);
    }

    @Test
    @DisplayName("every other refusal is a failure that costs nobody their registration")
    void failed() {
        FcmPushSender sender = sender(serviceAccount());

        sendStatus = 400;
        sendBody = fcmError(400, "INVALID_ARGUMENT", "INVALID_ARGUMENT", "Invalid value at 'message.android'");
        assertThat(sender.send(note())).isEqualTo(Result.FAILED);

        sendStatus = 429;
        sendBody = fcmError(429, "RESOURCE_EXHAUSTED", "QUOTA_EXCEEDED", "Quota exceeded");
        assertThat(sender.send(note())).isEqualTo(Result.FAILED);

        sendStatus = 503;
        sendBody = "upstream connect error";
        assertThat(sender.send(note())).isEqualTo(Result.FAILED);
    }

    @Test
    @DisplayName("Google refusing the service account is a failure, and so is a server nobody answers at")
    void noAccessToken() {
        tokenStatus = 400;
        assertThat(sender(serviceAccount()).send(note())).isEqualTo(Result.FAILED);
        assertThat(messages).isEmpty();

        FcmPushSender nowhere = new FcmPushSender(serviceAccount(), "http://127.0.0.1:9", "http://127.0.0.1:9/token", mapper);
        assertThat(nowhere.send(note())).isEqualTo(Result.FAILED);
    }
}
