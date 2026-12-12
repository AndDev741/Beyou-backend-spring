package beyou.beyouapp.backend.domain.connections.befree;

import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import beyou.beyouapp.backend.domain.connections.befree.BefreeApiException.Kind;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link BefreeApi} over HTTP: beFree's OAuth endpoints, and MCP in its Streamable HTTP form.
 *
 * <p><b>MCP by hand.</b> Two methods of the protocol are used ({@code tools/list} and
 * {@code tools/call}), each a JSON-RPC request posted to {@code /mcp}. That does not earn an
 * MCP client library and its reactive stack. What the protocol asks for around them is here:
 * a session is opened with {@code initialize} and {@code notifications/initialized}, its id
 * rides on every later request in {@code Mcp-Session-Id}, and when the server has forgotten the
 * session (404) a new one is opened and the request sent once more. An answer may come as
 * plain JSON or as a short event stream; both are read.
 *
 * <p>No answer body is ever logged. A ledger is private, and an error body can quote the
 * request. Log lines carry the status and the method and nothing else.
 *
 * <p>The JDK's HTTP client and not {@code HttpURLConnection}: the latter cannot report a 401
 * to a request that carried a body, and a 401 is how beFree says a connection was cut.
 */
@Component
@ConditionalOnProperty(name = "connections.befree.fake", havingValue = "false", matchIfMissing = true)
@Slf4j
public class BefreeHttpApi implements BefreeApi {

    /** The newest revision this client was written against. The server answers with the one it speaks. */
    static final String PROTOCOL_VERSION = "2025-06-18";
    /** A tool result past this is cut. A month of transactions fits; a whole ledger does not belong in a prompt. */
    static final int RESULT_MAX = 12_000;
    /** The name beFree shows the person on its consent screen and in its list of connected apps. */
    static final String CLIENT_NAME = "Beyou";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(20);
    private static final String ACCEPT = "application/json, text/event-stream";
    private static final String SESSION_HEADER = "Mcp-Session-Id";
    private static final String VERSION_HEADER = "MCP-Protocol-Version";
    private static final int TOOL_PAGES_MAX = 5;
    private static final int SESSIONS_MAX = 100;
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

    private final String base;
    private final RestClient http;
    private final ObjectMapper mapper;
    /** One MCP session per access token, keyed by the token's hash. */
    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong(1);

    private record Session(String id, String protocolVersion) {}

    private record Answer(int status, String sessionId, String contentType, String body) {}

    /** One JSON-RPC answer: a result, or the message of an error. */
    private record Reply(JsonNode result, String error) {}

    @Autowired
    public BefreeHttpApi(@Value("${connections.befree.url:}") String url, ObjectMapper mapper) {
        this(url, mapper, RestClient.builder().requestFactory(requestFactory()).build());
    }

    /** For tests, which point it at a server of their own. */
    BefreeHttpApi(String url, ObjectMapper mapper, RestClient http) {
        String clean = url == null ? "" : url.trim();
        this.base = clean.endsWith("/") ? clean.substring(0, clean.length() - 1) : clean;
        this.mapper = mapper;
        this.http = http;
    }

    static JdkClientHttpRequestFactory requestFactory() {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(READ_TIMEOUT);
        return factory;
    }

    @Override
    public boolean available() {
        return !base.isEmpty();
    }

    // ---- OAuth ----

    @Override
    public String register(String redirectUri) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_name", CLIENT_NAME);
        body.put("redirect_uris", List.of(redirectUri));
        Answer answer = post("/oauth/register", MediaType.APPLICATION_JSON, mapper.writeValueAsString(body), headers -> {});
        if (answer.status() != 200 && answer.status() != 201) {
            String reason = oauthError(answer.body());
            log.warn("beFree's registration endpoint answered {} ({})", answer.status(), reason);
            throw new BefreeApiException(answer.status() >= 500 ? Kind.FAILED : Kind.REFUSED,
                    "beFree refused the registration: " + reason);
        }
        String clientId = text(read(answer.body()), "client_id");
        if (clientId == null || clientId.isBlank()) {
            throw new BefreeApiException(Kind.FAILED, "beFree's registration answer carried no client id");
        }
        return clientId;
    }

    @Override
    public String authUrl(String clientId, String redirectUri, String state, String codeChallenge, boolean wantsWrite) {
        return base + "/oauth/authorize" + query(List.of(
                Map.entry("client_id", clientId),
                Map.entry("redirect_uri", redirectUri),
                Map.entry("response_type", "code"),
                Map.entry("code_challenge", codeChallenge),
                Map.entry("code_challenge_method", "S256"),
                Map.entry("state", state)));
    }

    @Override
    public Tokens exchange(String clientId, String redirectUri, String code, String codeVerifier) {
        return token(List.of(
                Map.entry("grant_type", "authorization_code"),
                Map.entry("code", code),
                Map.entry("redirect_uri", redirectUri),
                Map.entry("client_id", clientId),
                Map.entry("code_verifier", codeVerifier)));
    }

    @Override
    public Tokens refresh(String clientId, String refreshToken) {
        return token(List.of(
                Map.entry("grant_type", "refresh_token"),
                Map.entry("refresh_token", refreshToken),
                Map.entry("client_id", clientId)));
    }

    private Tokens token(List<Map.Entry<String, String>> form) {
        Answer answer = post("/oauth/token", MediaType.APPLICATION_FORM_URLENCODED, query(form).substring(1), headers -> {});
        if (answer.status() != 200) {
            String reason = oauthError(answer.body());
            log.warn("beFree's token endpoint answered {} ({})", answer.status(), reason);
            // invalid_grant: the refresh token was retired or the connection cut, or a code was
            // presented twice.
            Kind kind = "invalid_grant".equals(reason) ? Kind.UNAUTHORIZED
                    : answer.status() >= 500 ? Kind.FAILED : Kind.REFUSED;
            throw new BefreeApiException(kind, "beFree refused the token request: " + reason);
        }
        JsonNode json = read(answer.body());
        String accessToken = text(json, "access_token");
        String refreshToken = text(json, "refresh_token");
        if (accessToken == null || refreshToken == null) {
            throw new BefreeApiException(Kind.FAILED, "beFree's token answer carried no tokens");
        }
        String scope = text(json, "scope");
        boolean write = scope != null && List.of(scope.trim().split("\\s+")).contains("write");
        return new Tokens(accessToken, json.path("expires_in").asLong(3600), refreshToken, write);
    }

    @Override
    public boolean revoke(String token) {
        try {
            Answer answer = post("/oauth/revoke", MediaType.APPLICATION_FORM_URLENCODED,
                    query(List.of(Map.entry("token", token))).substring(1), headers -> {});
            if (answer.status() >= 200 && answer.status() < 300) {
                return true;
            }
            log.warn("beFree's revoke endpoint answered {}", answer.status());
            return false;
        } catch (BefreeApiException e) {
            log.warn("beFree's revoke endpoint did not answer: {}", e.kind());
            return false;
        }
    }

    // ---- MCP ----

    @Override
    public List<ToolInfo> listTools(String accessToken) {
        List<ToolInfo> tools = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < TOOL_PAGES_MAX; page++) {
            Map<String, Object> params = new LinkedHashMap<>();
            if (cursor != null) {
                params.put("cursor", cursor);
            }
            Reply reply = rpc(accessToken, "tools/list", params);
            if (reply.error() != null) {
                throw new BefreeApiException(Kind.FAILED, "beFree could not list its tools");
            }
            for (JsonNode tool : reply.result().path("tools")) {
                String name = text(tool, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                JsonNode annotations = tool.path("annotations");
                String title = text(tool, "title");
                tools.add(new ToolInfo(
                        name,
                        title != null ? title : text(annotations, "title"),
                        text(tool, "description"),
                        tool.path("inputSchema").isObject() ? mapper.convertValue(tool.path("inputSchema"), MAP) : Map.of(),
                        // Only a tool that says it changes nothing is taken as one that reads.
                        annotations.path("readOnlyHint").asBoolean(false)));
            }
            cursor = text(reply.result(), "nextCursor");
            if (cursor == null || cursor.isBlank()) {
                break;
            }
        }
        return tools;
    }

    @Override
    public ToolResult callTool(String accessToken, String name, Map<String, Object> arguments) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("arguments", arguments == null ? Map.of() : arguments);
        Reply reply = rpc(accessToken, "tools/call", params);
        if (reply.error() != null) {
            // A tool that does not exist or arguments of the wrong shape: an answer the caller
            // can correct, not a broken connection.
            return new ToolResult(cut(reply.error()), true);
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode part : reply.result().path("content")) {
            String piece = text(part, "text");
            if (piece != null) {
                text.append(text.length() == 0 ? "" : "\n").append(piece);
            }
        }
        if (text.length() == 0 && reply.result().path("structuredContent").isObject()) {
            text.append(reply.result().path("structuredContent").toString());
        }
        return new ToolResult(cut(text.toString()), reply.result().path("isError").asBoolean(false));
    }

    /** One request inside a session, opening one first when there is none or it has ended. */
    private Reply rpc(String accessToken, String method, Map<String, Object> params) {
        String key = sha256(accessToken);
        Session session = sessions.get(key);
        if (session == null) {
            session = open(accessToken, key);
        }
        long id = ids.getAndIncrement();
        Answer answer = mcp(accessToken, session, request(id, method, params));
        if (answer.status() == 404 || answer.status() == 400) {
            // The server no longer knows this session: it restarted, or the session sat unused
            // too long. The protocol's answer is a new session and the same request again.
            sessions.remove(key);
            session = open(accessToken, key);
            answer = mcp(accessToken, session, request(id, method, params));
        }
        if (answer.status() == 401) {
            sessions.remove(key);
            throw new BefreeApiException(Kind.UNAUTHORIZED, "beFree no longer accepts this connection");
        }
        if (answer.status() < 200 || answer.status() >= 300) {
            log.warn("beFree answered {} to {}", answer.status(), method);
            throw new BefreeApiException(Kind.FAILED, "beFree answered " + answer.status());
        }
        return reply(answer, id);
    }

    private Session open(String accessToken, String key) {
        long id = ids.getAndIncrement();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", PROTOCOL_VERSION);
        params.put("capabilities", Map.of());
        params.put("clientInfo", Map.of("name", CLIENT_NAME, "version", "1"));
        Answer answer = mcp(accessToken, null, request(id, "initialize", params));
        if (answer.status() == 401) {
            throw new BefreeApiException(Kind.UNAUTHORIZED, "beFree no longer accepts this connection");
        }
        if (answer.status() < 200 || answer.status() >= 300) {
            log.warn("beFree answered {} to initialize", answer.status());
            throw new BefreeApiException(Kind.FAILED, "beFree answered " + answer.status());
        }
        Reply reply = reply(answer, id);
        if (reply.error() != null) {
            throw new BefreeApiException(Kind.FAILED, "beFree refused to open an MCP session");
        }
        String version = text(reply.result(), "protocolVersion");
        Session session = new Session(answer.sessionId(), version == null ? PROTOCOL_VERSION : version);

        Map<String, Object> ready = new LinkedHashMap<>();
        ready.put("jsonrpc", "2.0");
        ready.put("method", "notifications/initialized");
        Answer acknowledged = mcp(accessToken, session, mapper.writeValueAsString(ready));
        if (acknowledged.status() >= 400) {
            log.warn("beFree answered {} to notifications/initialized", acknowledged.status());
            throw new BefreeApiException(Kind.FAILED, "beFree did not accept the MCP session");
        }
        if (sessions.size() >= SESSIONS_MAX) {
            // Access tokens last an hour and each brings a session. Old ones are of no use.
            sessions.clear();
        }
        sessions.put(key, session);
        return session;
    }

    private String request(long id, String method, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("method", method);
        body.put("params", params);
        return mapper.writeValueAsString(body);
    }

    private Answer mcp(String accessToken, Session session, String json) {
        return post("/mcp", MediaType.APPLICATION_JSON, json, headers -> {
            headers.setBearerAuth(accessToken);
            headers.set(HttpHeaders.ACCEPT, ACCEPT);
            if (session != null) {
                headers.set(VERSION_HEADER, session.protocolVersion());
                if (session.id() != null) {
                    headers.set(SESSION_HEADER, session.id());
                }
            }
        });
    }

    /** The answer to request {@code id}, out of a JSON body or a short event stream. */
    private Reply reply(Answer answer, long id) {
        JsonNode message = null;
        try {
            if (answer.contentType().startsWith(MediaType.TEXT_EVENT_STREAM_VALUE)) {
                StringBuilder data = new StringBuilder();
                for (String line : (answer.body() + "\n\n").split("\r?\n", -1)) {
                    if (line.startsWith("data:")) {
                        data.append(data.length() == 0 ? "" : "\n").append(line.substring(5).stripLeading());
                    } else if (line.isEmpty() && data.length() > 0) {
                        JsonNode event = mapper.readTree(data.toString());
                        data.setLength(0);
                        // The stream may also carry notifications; the answer is the one with this id.
                        if (event.path("id").asLong(-1) == id && (event.has("result") || event.has("error"))) {
                            message = event;
                        }
                    }
                }
            } else if (!answer.body().isBlank()) {
                message = mapper.readTree(answer.body());
            }
        } catch (RuntimeException e) {
            throw new BefreeApiException(Kind.FAILED, "beFree's answer could not be read", e);
        }
        if (message == null) {
            throw new BefreeApiException(Kind.FAILED, "beFree sent no answer to the request");
        }
        if (message.has("error")) {
            String text = text(message.path("error"), "message");
            return new Reply(null, text == null ? "beFree refused the request" : text);
        }
        return new Reply(message.path("result"), null);
    }

    // ---- plumbing ----

    private Answer post(String path, MediaType contentType, String body, Consumer<HttpHeaders> headers) {
        try {
            return http.post().uri(URI.create(base + path))
                    .contentType(contentType)
                    .headers(headers)
                    .body(body)
                    .exchange((request, response) -> {
                        MediaType type = response.getHeaders().getContentType();
                        return new Answer(
                                response.getStatusCode().value(),
                                response.getHeaders().getFirst(SESSION_HEADER),
                                type == null ? "" : type.toString(),
                                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8));
                    });
        } catch (ResourceAccessException e) {
            boolean unreachable = neverConnected(e);
            log.warn("beFree did not answer {} ({})", path, unreachable ? "could not connect" : "timed out or cut");
            throw new BefreeApiException(unreachable ? Kind.UNREACHABLE : Kind.FAILED, "beFree did not answer", e);
        } catch (RuntimeException e) {
            throw new BefreeApiException(Kind.FAILED, "The request to beFree could not be sent", e);
        }
    }

    /** Whether the failure happened before a connection existed, so nothing can have been done. */
    private static boolean neverConnected(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof UnknownHostException
                    || cause instanceof HttpConnectTimeoutException || cause instanceof UnresolvedAddressException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    private JsonNode read(String body) {
        try {
            return mapper.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (RuntimeException e) {
            throw new BefreeApiException(Kind.FAILED, "beFree's answer could not be read", e);
        }
    }

    /** The {@code error} code of an RFC 6749 refusal, or a word for a body that is not one. */
    private String oauthError(String body) {
        try {
            String error = text(mapper.readTree(body == null || body.isBlank() ? "{}" : body), "error");
            return error == null ? "no_reason_given" : error;
        } catch (RuntimeException e) {
            return "unreadable_answer";
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
    }

    private static String cut(String text) {
        return text.length() <= RESULT_MAX ? text
                : text.substring(0, RESULT_MAX) + "\n…(cut: the answer was longer. Ask for a narrower range)";
    }

    private static String query(List<Map.Entry<String, String>> pairs) {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> pair : pairs) {
            text.append(text.length() == 0 ? '?' : '&')
                    .append(pair.getKey())
                    .append('=')
                    .append(URLEncoder.encode(pair.getValue(), StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return text.toString();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
