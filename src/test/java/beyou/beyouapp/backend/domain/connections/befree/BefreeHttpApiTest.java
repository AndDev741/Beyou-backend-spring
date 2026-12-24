package beyou.beyouapp.backend.domain.connections.befree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.sun.net.httpserver.HttpServer;

import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.ToolInfo;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.ToolResult;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.Tokens;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException.Kind;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The one class that talks to beFree, against a real socket. A small HTTP server stands in for
 * beFree and answers the way its OAuth endpoints and its MCP endpoint do, so what is tested is
 * what goes over the wire: the bodies and headers sent, and how each kind of answer is read.
 *
 * <p>A real socket on purpose. The mistakes this class can make are wire mistakes (a 401 that
 * the HTTP client cannot report, an event stream read as JSON, a session id not sent back),
 * and a mocked client would agree with all of them.
 */
class BefreeHttpApiTest {

    private record Seen(String path, Map<String, List<String>> headers, String body) {
        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .map(e -> e.getValue().get(0)).findFirst().orElse(null);
        }
    }

    private record Answer(int status, String contentType, String body, String sessionId) {
        static Answer json(int status, String body) {
            return new Answer(status, "application/json", body, null);
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private Function<Seen, Answer> handler = request -> Answer.json(500, "{}");
    private BefreeHttpApi api;

    @BeforeEach
    void aServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            Seen request = new Seen(exchange.getRequestURI().getPath(), exchange.getRequestHeaders(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            seen.add(request);
            Answer answer = handler.apply(request);
            byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
            if (answer.contentType() != null) {
                exchange.getResponseHeaders().add("Content-Type", answer.contentType());
            }
            if (answer.sessionId() != null) {
                exchange.getResponseHeaders().add("Mcp-Session-Id", answer.sessionId());
            }
            exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        api = new BefreeHttpApi("http://127.0.0.1:" + server.getAddress().getPort() + "/", mapper,
                RestClient.builder().requestFactory(BefreeHttpApi.requestFactory()).build());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private JsonNode json(Seen request) {
        return mapper.readTree(request.body());
    }

    private List<String> methods() {
        List<String> methods = new ArrayList<>();
        for (Seen request : seen) {
            if (request.path().equals("/mcp")) {
                methods.add(json(request).path("method").asString());
            }
        }
        return methods;
    }

    /** beFree's MCP endpoint, as far as this client uses it. */
    private Answer mcp(Seen request, Function<JsonNode, Answer> toolAnswer) {
        JsonNode message = json(request);
        long id = message.path("id").asLong();
        return switch (message.path("method").asString()) {
            case "initialize" -> new Answer(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"result\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                    + "\"serverInfo\":{\"name\":\"beFree\"}}}", "session-1");
            case "notifications/initialized" -> new Answer(202, null, "", null);
            default -> toolAnswer.apply(message);
        };
    }

    private static Answer result(JsonNode request, String result) {
        return Answer.json(200, "{\"jsonrpc\":\"2.0\",\"id\":" + request.path("id").asLong() + ",\"result\":" + result + "}");
    }

    // ---- OAuth ----

    @Test
    @DisplayName("registering sends the name and the one return address, and reads the client id")
    void register() {
        handler = request -> Answer.json(201, "{\"client_id\":\"client_abc\",\"client_name\":\"Beyou\"}");

        assertThat(api.register("https://app.example.com/")).isEqualTo("client_abc");

        Seen request = seen.get(0);
        assertThat(request.path()).isEqualTo("/oauth/register");
        assertThat(request.header("Content-Type")).startsWith("application/json");
        assertThat(json(request).path("client_name").asString()).isEqualTo("Beyou");
        assertThat(json(request).path("redirect_uris").get(0).asString()).isEqualTo("https://app.example.com/");
    }

    @Test
    @DisplayName("an address beFree does not send codes to is a refusal, not a broken server")
    void registerRefused() {
        handler = request -> Answer.json(400, "{\"error\":\"invalid_redirect_uri\"}");

        assertThatThrownBy(() -> api.register("https://elsewhere.example.com/"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.REFUSED));
    }

    @Test
    @DisplayName("the consent address carries the PKCE challenge and the state, percent-encoded")
    void authUrl() {
        String url = api.authUrl("client_abc", "https://app.example.com/", "bfconn.w.s+t", "challenge", true);

        assertThat(url).startsWith("http://127.0.0.1:" + server.getAddress().getPort() + "/oauth/authorize?")
                .contains("client_id=client_abc", "redirect_uri=https%3A%2F%2Fapp.example.com%2F",
                        "response_type=code", "code_challenge=challenge", "code_challenge_method=S256",
                        "state=bfconn.w.s%2Bt");
    }

    @Test
    @DisplayName("trading the code posts a form with the verifier, and the scope says whether changes were allowed")
    void exchange() {
        handler = request -> Answer.json(200, "{\"access_token\":\"a1\",\"token_type\":\"Bearer\",\"expires_in\":3600,"
                + "\"refresh_token\":\"r1\",\"scope\":\"read write\"}");

        Tokens tokens = api.exchange("client_abc", "https://app.example.com/", "the code", "the-verifier");

        assertThat(tokens).isEqualTo(new Tokens("a1", 3600, "r1", true));
        Seen request = seen.get(0);
        assertThat(request.path()).isEqualTo("/oauth/token");
        assertThat(request.header("Content-Type")).startsWith("application/x-www-form-urlencoded");
        assertThat(request.body()).isEqualTo("grant_type=authorization_code&code=the%20code"
                + "&redirect_uri=https%3A%2F%2Fapp.example.com%2F&client_id=client_abc&code_verifier=the-verifier");
    }

    @Test
    @DisplayName("a grant that only reads comes back without the right to change")
    void readOnlyGrant() {
        handler = request -> Answer.json(200, "{\"access_token\":\"a1\",\"expires_in\":3600,"
                + "\"refresh_token\":\"r1\",\"scope\":\"read\"}");

        assertThat(api.refresh("client_abc", "r0").write()).isFalse();
        assertThat(seen.get(0).body()).isEqualTo("grant_type=refresh_token&refresh_token=r0&client_id=client_abc");
    }

    @Test
    @DisplayName("a retired refresh token reads as a connection that was cut")
    void retiredRefreshToken() {
        handler = request -> Answer.json(400, "{\"error\":\"invalid_grant\",\"error_description\":\"retired\"}");

        assertThatThrownBy(() -> api.refresh("client_abc", "r0"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNAUTHORIZED));
    }

    @Test
    @DisplayName("revoking posts the token and reports whether beFree confirmed")
    void revoke() {
        handler = request -> new Answer(200, null, "", null);
        assertThat(api.revoke("r1")).isTrue();
        assertThat(seen.get(0).path()).isEqualTo("/oauth/revoke");
        assertThat(seen.get(0).body()).isEqualTo("token=r1");

        handler = request -> Answer.json(500, "{}");
        assertThat(api.revoke("r1")).isFalse();
    }

    // ---- MCP ----

    @Test
    @DisplayName("a call opens a session first, sends its id and the agreed version back, and reads an event stream")
    void toolCallOverASession() {
        handler = request -> mcp(request, message -> new Answer(200, "text/event-stream",
                // A notification first, as a server may send, then the answer to this request.
                "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\",\"params\":{}}\n\n"
                        + "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":" + message.path("id").asLong()
                        + ",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Spent 1840.50 EUR\"}],\"isError\":false}}\n\n",
                null));

        ToolResult first = api.callTool("token-1", "get_month_summary", Map.of("month", "2026-12"));
        ToolResult second = api.callTool("token-1", "get_month_summary", Map.of());

        assertThat(first).isEqualTo(new ToolResult("Spent 1840.50 EUR", false));
        assertThat(second.text()).isEqualTo("Spent 1840.50 EUR");
        assertThat(methods()).as("one session serves both calls")
                .containsExactly("initialize", "notifications/initialized", "tools/call", "tools/call");
        Seen call = seen.get(2);
        assertThat(call.header("Authorization")).isEqualTo("Bearer token-1");
        assertThat(call.header("Accept")).isEqualTo("application/json, text/event-stream");
        assertThat(call.header("Mcp-Session-Id")).isEqualTo("session-1");
        assertThat(call.header("MCP-Protocol-Version")).isEqualTo("2025-03-26");
        assertThat(json(call).path("params").path("name").asString()).isEqualTo("get_month_summary");
        assertThat(json(call).path("params").path("arguments").path("month").asString()).isEqualTo("2026-12");
        assertThat(seen.get(0).header("Mcp-Session-Id")).as("the opening request has no session yet").isNull();
        assertThat(json(seen.get(0)).path("params").path("protocolVersion").asString())
                .isEqualTo(BefreeHttpApi.PROTOCOL_VERSION);
    }

    @Test
    @DisplayName("another token gets a session of its own")
    void aSessionPerToken() {
        handler = request -> mcp(request, message -> result(message, "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}"));

        api.callTool("token-1", "t", Map.of());
        api.callTool("token-2", "t", Map.of());

        assertThat(methods()).containsExactly("initialize", "notifications/initialized", "tools/call",
                "initialize", "notifications/initialized", "tools/call");
    }

    @Test
    @DisplayName("a session the server forgot is opened again and the request sent once more")
    void aForgottenSession() {
        int[] calls = {0};
        handler = request -> mcp(request, message -> ++calls[0] == 2
                ? Answer.json(404, "{}")
                : result(message, "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}"));

        api.callTool("token-1", "t", Map.of());
        ToolResult afterRestart = api.callTool("token-1", "t", Map.of());

        assertThat(afterRestart.text()).isEqualTo("ok");
        assertThat(methods()).containsExactly("initialize", "notifications/initialized", "tools/call",
                "tools/call", "initialize", "notifications/initialized", "tools/call");
    }

    @Test
    @DisplayName("a 401 to a request that carried a body is reported as a cut connection")
    void unauthorized() {
        handler = request -> new Answer(401, null, "", null);

        assertThatThrownBy(() -> api.listTools("token-1"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNAUTHORIZED));

        handler = request -> mcp(request, message -> new Answer(401, null, "", null));
        assertThatThrownBy(() -> api.callTool("token-2", "t", Map.of()))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNAUTHORIZED));
    }

    @Test
    @DisplayName("the tool list follows the cursor and takes only beFree's own word for read-only")
    void listTools() {
        handler = request -> mcp(request, message -> message.path("params").has("cursor")
                ? result(message, "{\"tools\":[{\"name\":\"unmarked\",\"description\":\"Says nothing about itself\"}]}")
                : result(message, "{\"tools\":["
                        + "{\"name\":\"get_month_summary\",\"title\":\"Month summary\",\"description\":\"Reads\","
                        + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"month\":{\"type\":\"string\"}}},"
                        + "\"annotations\":{\"readOnlyHint\":true}},"
                        + "{\"name\":\"add_transaction\",\"description\":\"Writes\","
                        + "\"annotations\":{\"title\":\"Add a transaction\",\"readOnlyHint\":false}}],"
                        + "\"nextCursor\":\"page-2\"}"));

        List<ToolInfo> tools = api.listTools("token-1");

        assertThat(tools).extracting(ToolInfo::name).containsExactly("get_month_summary", "add_transaction", "unmarked");
        assertThat(tools).extracting(ToolInfo::readOnly).containsExactly(true, false, false);
        assertThat(tools.get(0).title()).isEqualTo("Month summary");
        assertThat(tools.get(1).title()).isEqualTo("Add a transaction");
        assertThat(tools.get(0).inputSchema()).containsKey("properties");
        assertThat(tools.get(2).inputSchema()).isEmpty();
    }

    @Test
    @DisplayName("a tool that refuses is an answer with the error flag, whichever way the server says it")
    void aToolThatRefuses() {
        handler = request -> mcp(request, message -> result(message,
                "{\"content\":[{\"type\":\"text\",\"text\":\"No such category\"}],\"isError\":true}"));
        assertThat(api.callTool("token-1", "add_transaction", Map.of())).isEqualTo(new ToolResult("No such category", true));

        handler = request -> mcp(request, message -> Answer.json(200, "{\"jsonrpc\":\"2.0\",\"id\":"
                + message.path("id").asLong() + ",\"error\":{\"code\":-32602,\"message\":\"Unknown tool: nope\"}}"));
        assertThat(api.callTool("token-1", "nope", Map.of())).isEqualTo(new ToolResult("Unknown tool: nope", true));
    }

    @Test
    @DisplayName("an answer longer than a prompt should carry is cut, and says so")
    void aLongAnswerIsCut() {
        String huge = "x".repeat(BefreeHttpApi.RESULT_MAX + 500);
        handler = request -> mcp(request, message -> result(message, "{\"content\":[{\"type\":\"text\",\"text\":\"" + huge + "\"}]}"));

        String text = api.callTool("token-1", "list_transactions", Map.of()).text();

        assertThat(text).startsWith("x".repeat(100)).contains("cut").hasSizeLessThan(BefreeHttpApi.RESULT_MAX + 200);
    }

    @Test
    @DisplayName("a server error is a failure, and a server that is not there is told apart from it")
    void failedAndUnreachable() throws IOException {
        handler = request -> mcp(request, message -> Answer.json(503, "{}"));
        assertThatThrownBy(() -> api.callTool("token-1", "t", Map.of()))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        BefreeHttpApi nowhere = new BefreeHttpApi("http://127.0.0.1:" + closedPort, mapper,
                RestClient.builder().requestFactory(BefreeHttpApi.requestFactory()).build());
        assertThatThrownBy(() -> nowhere.register("https://app.example.com/"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNREACHABLE));
    }

    @Test
    @DisplayName("with no address configured the feature is off")
    void notConfigured() {
        assertThat(new BefreeHttpApi(" ", mapper, RestClient.builder().build()).available()).isFalse();
        assertThat(api.available()).isTrue();
    }
}
