package beyou.beyouapp.backend.domain.connections.notion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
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

import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.Tokens;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi.ToolInfo;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What is Notion's own in the client, against a real socket: the sign-in addresses come from a
 * metadata document, registration and the token requests carry what Notion's guide for MCP
 * clients asks for, a grant always covers changing things, and a tool counts as one that only
 * reads when Notion marks it or its name is on the short list.
 *
 * <p>The protocol both apps share (sessions, event streams, a 401, a result cut short) is
 * covered once, in {@code BefreeHttpApiTest}.
 */
class NotionHttpApiTest {

    private record Seen(String method, String path, Map<String, List<String>> headers, String body) {
        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .map(e -> e.getValue().get(0)).findFirst().orElse(null);
        }

        Map<String, String> form() {
            Map<String, String> fields = new LinkedHashMap<>();
            for (String pair : body.split("&")) {
                int equals = pair.indexOf('=');
                fields.put(pair.substring(0, equals), URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
            }
            return fields;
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
    private String base;
    private Function<Seen, Answer> handler = request -> Answer.json(500, "{}");
    private NotionHttpApi api;

    @BeforeEach
    void aServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            Seen request = new Seen(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            seen.add(request);
            Answer answer = request.path().equals("/.well-known/oauth-authorization-server") && metadata != null
                    ? Answer.json(200, metadata) : handler.apply(request);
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
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        metadata = metadata(base, base);
        api = new NotionHttpApi(base, mapper,
                RestClient.builder().requestFactory(NotionHttpApi.requestFactory()).build());
    }

    private String metadata;

    /** A metadata document shaped like Notion's, with the endpoints on {@code endpointsAt}. */
    private static String metadata(String issuer, String endpointsAt) {
        return "{\"issuer\":\"" + issuer + "\","
                + "\"authorization_endpoint\":\"" + endpointsAt + "/authorize\","
                + "\"token_endpoint\":\"" + endpointsAt + "/token\","
                + "\"registration_endpoint\":\"" + endpointsAt + "/register\","
                + "\"revocation_endpoint\":\"" + endpointsAt + "/token\","
                + "\"code_challenge_methods_supported\":[\"S256\"],"
                + "\"authorization_response_iss_parameter_supported\":true}";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private List<Seen> to(String path) {
        return seen.stream().filter(request -> request.path().equals(path)).toList();
    }

    private static final String TOKENS = "{\"access_token\":\"at-1\",\"token_type\":\"bearer\",\"expires_in\":28800,"
            + "\"refresh_token\":\"rt-1\",\"workspace_name\":\"André's Notion\",\"workspace_id\":\"w1\"}";

    // ---- where the sign-in lives ----

    @Test
    @DisplayName("the sign-in addresses come from the metadata document, read once for many requests")
    void discovery() {
        handler = request -> Answer.json(201, "{\"client_id\":\"client_n\"}");

        api.register("https://app.example.com/");
        api.register("https://app.example.com/");
        String consent = api.authUrl("client_n", "https://app.example.com/", "ntconn.w.s", "challenge", true);

        assertThat(to("/.well-known/oauth-authorization-server")).hasSize(1);
        assertThat(to("/.well-known/oauth-authorization-server").get(0).method()).isEqualTo("GET");
        assertThat(to("/register")).hasSize(2);
        assertThat(consent).startsWith(base + "/authorize?");
        assertThat(api.issuer()).isEqualTo(base);
    }

    @Test
    @DisplayName("a metadata document that sends the sign-in to another host is refused, and nothing is sent there")
    void endpointsOnAnotherHost() {
        metadata = metadata(base, "https://evil.example");

        assertThatThrownBy(() -> api.register("https://app.example.com/"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));
        assertThatThrownBy(() -> api.authUrl("c", "https://app.example.com/", "s", "ch", true))
                .isInstanceOf(McpAppException.class);

        assertThat(seen).allMatch(request -> request.path().equals("/.well-known/oauth-authorization-server"));
    }

    @Test
    @DisplayName("a metadata document with an endpoint missing, or none at all, fails the step with no guess")
    void brokenMetadata() {
        metadata = "{\"issuer\":\"" + base + "\",\"authorization_endpoint\":\"" + base + "/authorize\"}";
        assertThatThrownBy(() -> api.register("https://app.example.com/"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));

        metadata = null;
        handler = request -> Answer.json(404, "{}");
        assertThatThrownBy(() -> api.register("https://app.example.com/"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));
        assertThat(to("/register")).isEmpty();
    }

    // ---- registration and consent ----

    @Test
    @DisplayName("registering names the grant types, the response type and that there is no client secret")
    void register() {
        handler = request -> Answer.json(201, "{\"client_id\":\"client_n\"}");

        assertThat(api.register("https://app.example.com/")).isEqualTo("client_n");

        JsonNode body = mapper.readTree(to("/register").get(0).body());
        assertThat(body.path("client_name").asString()).isEqualTo("Beyou");
        assertThat(body.path("redirect_uris").toString()).isEqualTo("[\"https://app.example.com/\"]");
        assertThat(body.path("grant_types").toString()).isEqualTo("[\"authorization_code\",\"refresh_token\"]");
        assertThat(body.path("response_types").toString()).isEqualTo("[\"code\"]");
        assertThat(body.path("token_endpoint_auth_method").asString()).isEqualTo("none");
    }

    @Test
    @DisplayName("the consent address names the MCP endpoint as the resource, carries PKCE and asks for the screen every time")
    void consentAddress() {
        String consent = api.authUrl("client_n", "https://app.example.com/", "ntconn.w.s", "the-challenge", false);

        assertThat(consent).contains(
                "client_id=client_n",
                "redirect_uri=https%3A%2F%2Fapp.example.com%2F",
                "response_type=code",
                "code_challenge=the-challenge",
                "code_challenge_method=S256",
                "state=ntconn.w.s",
                "resource=" + java.net.URLEncoder.encode(base + "/mcp", StandardCharsets.UTF_8),
                "prompt=consent");
    }

    // ---- tokens ----

    @Test
    @DisplayName("the code is traded with the verifier and the resource, and the answer gives a grant that may change things and names the workspace")
    void exchange() {
        handler = request -> Answer.json(200, TOKENS);

        Tokens tokens = api.exchange("client_n", "https://app.example.com/", "the-code", "the-verifier");

        Map<String, String> form = to("/token").get(0).form();
        assertThat(form).containsEntry("grant_type", "authorization_code").containsEntry("code", "the-code")
                .containsEntry("redirect_uri", "https://app.example.com/").containsEntry("client_id", "client_n")
                .containsEntry("code_verifier", "the-verifier").containsEntry("resource", base + "/mcp");
        assertThat(tokens.accessToken()).isEqualTo("at-1");
        assertThat(tokens.refreshToken()).isEqualTo("rt-1");
        assertThat(tokens.expiresInSeconds()).isEqualTo(28800);
        // No scope in the answer, and still a grant that covers changes: Notion has no other kind.
        assertThat(tokens.write()).isTrue();
        assertThat(tokens.account()).isEqualTo("André's Notion");
    }

    @Test
    @DisplayName("a renewal names the resource again and keeps the token it presented when Notion sends no new one")
    void refresh() {
        handler = request -> Answer.json(200, "{\"access_token\":\"at-2\",\"token_type\":\"bearer\",\"expires_in\":28800}");

        Tokens tokens = api.refresh("client_n", "rt-1");

        Map<String, String> form = to("/token").get(0).form();
        assertThat(form).containsEntry("grant_type", "refresh_token").containsEntry("refresh_token", "rt-1")
                .containsEntry("client_id", "client_n").containsEntry("resource", base + "/mcp");
        assertThat(tokens.accessToken()).isEqualTo("at-2");
        assertThat(tokens.refreshToken()).isEqualTo("rt-1");
        assertThat(tokens.account()).as("the workspace is named with the first tokens only").isNull();
    }

    @Test
    @DisplayName("a renewal that brings a new refresh token hands that one on")
    void refreshRotates() {
        handler = request -> Answer.json(200, "{\"access_token\":\"at-2\",\"refresh_token\":\"rt-2\",\"expires_in\":28800}");

        assertThat(api.refresh("client_n", "rt-1").refreshToken()).isEqualTo("rt-2");
    }

    @Test
    @DisplayName("invalid_grant is the grant being gone; a code traded with no refresh token back is a failure")
    void refusedTokens() {
        handler = request -> Answer.json(400, "{\"error\":\"invalid_grant\"}");
        assertThatThrownBy(() -> api.refresh("client_n", "rt-old"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNAUTHORIZED));

        handler = request -> Answer.json(200, "{\"access_token\":\"at-1\"}");
        assertThatThrownBy(() -> api.exchange("client_n", "https://app.example.com/", "code", "verifier"))
                .isInstanceOfSatisfying(McpAppException.class, e -> assertThat(e.kind()).isEqualTo(Kind.FAILED));
    }

    @Test
    @DisplayName("revoking posts the token and the client to the address the metadata names")
    void revoke() {
        handler = request -> Answer.json(200, "{}");

        assertThat(api.revoke("client_n", "rt-1")).isTrue();

        Map<String, String> form = to("/token").get(0).form();
        assertThat(form).containsEntry("token", "rt-1").containsEntry("client_id", "client_n")
                .doesNotContainKey("grant_type");

        handler = request -> Answer.json(400, "{\"error\":\"unsupported\"}");
        assertThat(api.revoke("client_n", "rt-1")).as("a refusal is reported, not thrown").isFalse();
    }

    // ---- which tools only read ----

    @Test
    @DisplayName("a tool reads when Notion marks it or its name is on the list; every other tool is one that changes something")
    void whichToolsRead() {
        handler = request -> {
            JsonNode message = mapper.readTree(request.body());
            long id = message.path("id").asLong();
            return switch (message.path("method").asString()) {
                case "initialize" -> new Answer(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":" + id
                        + ",\"result\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{}}}", "session-n");
                case "notifications/initialized" -> new Answer(202, null, "", null);
                default -> Answer.json(200, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{\"tools\":["
                        + "{\"name\":\"notion-search\",\"description\":\"Search\",\"inputSchema\":{\"type\":\"object\"}},"
                        + "{\"name\":\"notion-fetch\",\"inputSchema\":{\"type\":\"object\"}},"
                        + "{\"name\":\"notion-create-pages\",\"inputSchema\":{\"type\":\"object\"}},"
                        + "{\"name\":\"notion-update-page\",\"annotations\":{\"readOnlyHint\":false},\"inputSchema\":{\"type\":\"object\"}},"
                        + "{\"name\":\"notion-query-something-new\",\"annotations\":{\"readOnlyHint\":true},\"inputSchema\":{\"type\":\"object\"}},"
                        + "{\"name\":\"notion-get-or-create-thing\",\"inputSchema\":{\"type\":\"object\"}}]}}");
            };
        };

        List<ToolInfo> tools = api.listTools("at-1");

        assertThat(tools).extracting(ToolInfo::name, ToolInfo::readOnly).containsExactly(
                org.assertj.core.groups.Tuple.tuple("notion-search", true),
                org.assertj.core.groups.Tuple.tuple("notion-fetch", true),
                org.assertj.core.groups.Tuple.tuple("notion-create-pages", false),
                org.assertj.core.groups.Tuple.tuple("notion-update-page", false),
                // Marked by Notion itself, though this client has never heard of it.
                org.assertj.core.groups.Tuple.tuple("notion-query-something-new", true),
                // Unknown and unmarked: a name that starts like a read is not taken for one.
                org.assertj.core.groups.Tuple.tuple("notion-get-or-create-thing", false));
        Seen list = to("/mcp").get(2);
        assertThat(list.header("Authorization")).isEqualTo("Bearer at-1");
        assertThat(list.header("Mcp-Session-Id")).isEqualTo("session-n");
        assertThat(list.header("MCP-Protocol-Version")).isEqualTo("2025-06-18");
    }

    @Test
    @DisplayName("the list of names taken as reads holds searches and fetches only")
    void theReadList() {
        assertThat(NotionHttpApi.READ_TOOLS).allMatch(name -> name.contains("search") || name.contains("fetch")
                || name.contains("-get-"));
        assertThat(NotionHttpApi.READ_TOOLS).noneMatch(name -> name.contains("create") || name.contains("update")
                || name.contains("move") || name.contains("delete") || name.contains("duplicate")
                || name.contains("comment") && !name.contains("get"));
    }

    @Test
    @DisplayName("no address, no Notion")
    void unavailable() {
        assertThat(new NotionHttpApi(" ", mapper, RestClient.builder().build()).available()).isFalse();
        assertThat(api.available()).isTrue();
    }
}
