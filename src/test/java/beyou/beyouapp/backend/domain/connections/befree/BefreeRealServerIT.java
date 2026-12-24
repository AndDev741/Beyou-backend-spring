package beyou.beyouapp.backend.domain.connections.befree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.ToolInfo;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.ToolResult;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.Tokens;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException.Kind;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link BefreeHttpApi} against a beFree that is running, for the day beFree changes.
 *
 * <p>Every other test here answers the way this code believes beFree answers. This one asks
 * beFree. It is skipped unless it is told where one runs, and it writes to that ledger, so it
 * is only ever pointed at a beFree started for the purpose:
 *
 * <pre>
 * # in a beFree checkout, with the redirect below allowed
 * BEFREE_OAUTH_ALLOWED_REDIRECT_URIS=https://app.beyouweb.com/ ./mvnw quarkus:dev -Dquarkus.http.port=8097
 * # here
 * ./mvnw test -Dtest=BefreeRealServerIT -Dbefree.real.url=http://127.0.0.1:8097 \
 *     -Dbefree.real.user=&lt;owner&gt; -Dbefree.real.password=&lt;dev password&gt;
 * </pre>
 *
 * <p>The person's part of the trip (signing in at beFree and answering its consent screen) is
 * done here over the same two calls beFree's own page makes.
 */
@EnabledIfSystemProperty(named = "befree.real.url", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BefreeRealServerIT {

    private static final String REDIRECT = System.getProperty("befree.real.redirect", "https://app.beyouweb.com/");

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient browser = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private String base;
    private String sessionCookie;
    private BefreeHttpApi api;

    /** One connection that may change the ledger, shared by the ordered tests below. */
    private String clientId;
    private Tokens tokens;

    @BeforeAll
    void signInAtBefree() throws Exception {
        base = System.getProperty("befree.real.url").replaceAll("/+$", "");
        api = new BefreeHttpApi(base, mapper);
        String form = "j_username=" + encode(System.getProperty("befree.real.user", ""))
                + "&j_password=" + encode(System.getProperty("befree.real.password", ""));
        HttpResponse<String> answer = browser.send(HttpRequest.newBuilder(URI.create(base + "/api/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        sessionCookie = answer.headers().allValues("set-cookie").stream()
                .filter(cookie -> cookie.startsWith("befree-session="))
                .map(cookie -> cookie.substring(0, cookie.indexOf(';')))
                .findFirst().orElse(null);
        assertThat(sessionCookie).as("beFree took the sign-in (status %s)", answer.statusCode()).isNotNull();
    }

    @Test
    @Order(1)
    @DisplayName("the trip: register, consent, and a code traded for tokens that may change the ledger")
    void theTrip() throws Exception {
        clientId = api.register(REDIRECT);
        assertThat(clientId).isNotBlank();

        tokens = connect(clientId, true);

        assertThat(tokens.accessToken()).isNotBlank();
        assertThat(tokens.refreshToken()).isNotBlank();
        assertThat(tokens.expiresInSeconds()).isPositive();
        assertThat(tokens.write()).as("the person ticked changing, and the scope says so").isTrue();
    }

    @Test
    @Order(2)
    @DisplayName("the consent screen names Beyou and the web address the answer goes to")
    void theConsentScreen() throws Exception {
        String url = api.authUrl(clientId, REDIRECT, "bfconn.w.screen", challenge("screen-verifier-screen-verifier-screen-verifier"), true);
        assertThat(url).startsWith(base + "/oauth/authorize?");

        JsonNode consent = mapper.readTree(consentCall("GET", query(url), null).body());

        assertThat(consent.path("app").asString()).isEqualTo(BefreeHttpApi.CLIENT_NAME);
        assertThat(consent.path("redirectHost").asString()).isEqualTo(URI.create(REDIRECT).getHost());
        assertThat(consent.path("local").asBoolean()).isFalse();
    }

    @Test
    @Order(3)
    @DisplayName("the catalogue says which tools read and which change the ledger")
    void theCatalogue() {
        List<ToolInfo> tools = api.listTools(tokens.accessToken());

        ToolInfo today = tool(tools, "today");
        ToolInfo record = tool(tools, "recordTransaction");
        assertThat(today.readOnly()).isTrue();
        assertThat(today.title()).isNotBlank();
        assertThat(today.description()).isNotBlank();
        assertThat(record.readOnly()).isFalse();
        assertThat(record.inputSchema()).containsKey("properties");
        assertThat(tools).as("every tool says in words what it is").allSatisfy(tool -> {
            assertThat(tool.title()).isNotBlank();
            assertThat(tool.description()).isNotBlank();
        });
    }

    @Test
    @Order(4)
    @DisplayName("a read comes back as text, and a second call rides the same session")
    void aRead() {
        ToolResult today = api.callTool(tokens.accessToken(), "today", Map.of());
        ToolResult categories = api.callTool(tokens.accessToken(), "listCategories", null);

        assertThat(today.error()).isFalse();
        assertThat(today.text()).isNotBlank();
        assertThat(categories.error()).isFalse();
    }

    @Test
    @Order(5)
    @DisplayName("a change is recorded, and the ledger then shows it")
    void aChange() {
        String label = "Beyou contract check " + System.nanoTime();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("amount", 12.5);
        arguments.put("type", "EXPENSE");
        arguments.put("description", label);

        ToolResult recorded = api.callTool(tokens.accessToken(), "recordTransaction", arguments);
        ToolResult listed = api.callTool(tokens.accessToken(), "listTransactions", Map.of("limit", 5));

        assertThat(recorded.error()).as(recorded.text()).isFalse();
        assertThat(listed.text()).contains(label);
    }

    @Test
    @Order(6)
    @DisplayName("a tool that does not exist, or arguments it cannot take, is an answer and not a broken connection")
    void aBadCall() {
        ToolResult unknown = api.callTool(tokens.accessToken(), "noSuchTool", Map.of());
        ToolResult wrong = api.callTool(tokens.accessToken(), "recordTransaction", Map.of("amount", "a lot"));

        assertThat(unknown.error()).isTrue();
        assertThat(wrong.error()).isTrue();
        assertThat(api.callTool(tokens.accessToken(), "today", Map.of()).error())
                .as("the session still works afterwards").isFalse();
    }

    /**
     * beFree keeps a traded-in refresh token working for a minute, so an answer lost on the way
     * does not cut a healthy connection. This server never relies on that: it stores the new
     * token before it uses the access token.
     */
    @Test
    @Order(7)
    @DisplayName("renewing replaces the refresh token, and the one traded in still works for a moment")
    void renewing() {
        Tokens renewed = api.refresh(clientId, tokens.refreshToken());

        assertThat(renewed.refreshToken()).isNotEqualTo(tokens.refreshToken());
        assertThat(renewed.accessToken()).isNotEqualTo(tokens.accessToken());
        assertThat(renewed.write()).isTrue();
        assertThat(api.callTool(renewed.accessToken(), "today", Map.of()).error()).isFalse();
        Tokens again = api.refresh(clientId, tokens.refreshToken());
        assertThat(again.refreshToken()).isNotEqualTo(renewed.refreshToken());
        tokens = again;
    }

    /**
     * The rule that makes a stale token dangerous: presented after its minute, a retired refresh
     * token ends the whole connection, the newer tokens included. It waits out beFree's grace,
     * so it only runs when asked ({@code -Dbefree.real.slow=true}).
     */
    @Test
    @Order(13)
    @EnabledIfSystemProperty(named = "befree.real.slow", matches = "true")
    @DisplayName("a retired refresh token presented after its minute ends the connection, and that reads as a cut grant")
    void aRetiredTokenAfterItsMinute() throws Exception {
        String client = api.register(REDIRECT);
        Tokens first = connect(client, false);
        Tokens second = api.refresh(client, first.refreshToken());

        Thread.sleep(62_000);

        assertThatThrownBy(() -> api.refresh(client, first.refreshToken()))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
        assertThatThrownBy(() -> api.refresh(client, second.refreshToken()))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
        assertThatThrownBy(() -> api.listTools(second.accessToken()))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
    }

    @Test
    @Order(8)
    @DisplayName("a grant for reading is not shown the tools that change, and cannot call one")
    void aGrantForReading() throws Exception {
        String reader = api.register(REDIRECT);
        Tokens reading = connect(reader, false);

        assertThat(reading.write()).isFalse();
        List<ToolInfo> tools = api.listTools(reading.accessToken());
        assertThat(tools).isNotEmpty().allSatisfy(tool -> assertThat(tool.readOnly()).isTrue());
        assertThat(api.callTool(reading.accessToken(), "today", Map.of()).error()).isFalse();
        ToolResult refused = api.callTool(reading.accessToken(), "recordTransaction",
                Map.of("amount", 1, "type", "EXPENSE"));
        assertThat(refused.error()).isTrue();
        assertThat(api.revoke(reading.refreshToken())).isTrue();
    }

    @Test
    @Order(9)
    @DisplayName("a code is single use and tied to the verifier that asked for it")
    void aCodeIsSingleUse() throws Exception {
        String client = api.register(REDIRECT);
        String verifier = verifier();
        String code = codeFor(client, verifier, true);

        assertThatThrownBy(() -> api.exchange(client, REDIRECT, code, verifier()))
                .isInstanceOf(McpAppException.class);
        // beFree may retire a code at the first wrong attempt; either way a second attempt with
        // the right verifier after a successful one must fail.
        String second = codeFor(client, verifier, true);
        Tokens first = api.exchange(client, REDIRECT, second, verifier);
        assertThatThrownBy(() -> api.exchange(client, REDIRECT, second, verifier))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
        api.revoke(first.refreshToken());
    }

    @Test
    @Order(10)
    @DisplayName("an address beFree was not told about is refused at registration")
    void anUnknownAddress() {
        assertThatThrownBy(() -> api.register("https://not-on-the-list.example/"))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.REFUSED));
    }

    @Test
    @Order(11)
    @DisplayName("a token that was never issued is told apart from a server that is down")
    void anUnknownToken() {
        assertThatThrownBy(() -> api.listTools("not-a-token"))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
    }

    @Test
    @Order(12)
    @DisplayName("disconnecting ends the grant: the access token stops working and so does the refresh token")
    void disconnecting() {
        assertThat(api.revoke(tokens.refreshToken())).isTrue();

        assertThatThrownBy(() -> api.callTool(tokens.accessToken(), "today", Map.of()))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
        assertThatThrownBy(() -> api.refresh(clientId, tokens.refreshToken()))
                .isInstanceOfSatisfying(McpAppException.class,
                        refused -> assertThat(refused.kind()).isEqualTo(Kind.UNAUTHORIZED));
    }

    // ---- the person's part ----

    private Tokens connect(String client, boolean write) throws Exception {
        String verifier = verifier();
        return api.exchange(client, REDIRECT, codeFor(client, verifier, write), verifier);
    }

    /** Answers the consent screen the way beFree's page does and reads the code off the redirect. */
    private String codeFor(String client, String verifier, boolean write) throws Exception {
        String state = "bfconn.w." + System.nanoTime();
        String url = api.authUrl(client, REDIRECT, state, challenge(verifier), write);
        HttpResponse<String> answer = consentCall("POST", query(url),
                "{\"approve\":true,\"write\":" + write + "}");
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        String redirect = mapper.readTree(answer.body()).path("redirect").asString();
        assertThat(redirect).startsWith(REDIRECT);
        Map<String, String> back = params(URI.create(redirect).getRawQuery());
        assertThat(back.get("state")).as("the state comes back untouched").isEqualTo(state);
        return back.get("code");
    }

    private HttpResponse<String> consentCall(String method, String query, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/api/oauth/authorize?" + query))
                .header("Cookie", sessionCookie)
                .header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static ToolInfo tool(List<ToolInfo> tools, String name) {
        return tools.stream().filter(tool -> tool.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("beFree publishes no tool named " + name));
    }

    private static String query(String url) {
        return url.substring(url.indexOf('?') + 1);
    }

    private static Map<String, String> params(String query) {
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            int at = pair.indexOf('=');
            params.put(URLDecoder.decode(pair.substring(0, at), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(at + 1), StandardCharsets.UTF_8));
        }
        return params;
    }

    private static String verifier() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
