package beyou.beyouapp.backend.domain.connections.mcp;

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
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import beyou.beyouapp.backend.domain.connections.mcp.McpAppException.Kind;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link McpAppApi} over HTTP: an app's OAuth endpoints, and MCP in its Streamable HTTP form.
 * One class for every app; what differs between them is a {@link Profile}.
 *
 * <p><b>MCP by hand.</b> Two methods of the protocol are used ({@code tools/list} and
 * {@code tools/call}), each a JSON-RPC request posted to the MCP endpoint. That does not earn
 * an MCP client library and its reactive stack. What the protocol asks for around them is here:
 * a session is opened with {@code initialize} and {@code notifications/initialized}, its id
 * rides on every later request in {@code Mcp-Session-Id}, and when the server has forgotten the
 * session (404) a new one is opened and the request sent once more. An answer may come as
 * plain JSON or as a short event stream; both are read.
 *
 * <p><b>Where the sign-in lives.</b> An app either has fixed paths ({@link Paths}) or publishes
 * them in its authorization server metadata (RFC 8414), read once an hour. A published address
 * is used only when it is on the app's own origin, so a changed metadata document cannot send a
 * code or a token to another host.
 *
 * <p>No answer body is ever logged. What an app holds is private, and an error body can quote
 * the request. Log lines carry the status and the method and nothing else.
 *
 * <p>The JDK's HTTP client and not {@code HttpURLConnection}: the latter cannot report a 401
 * to a request that carried a body, and a 401 is how an app says a connection was cut.
 */
@Slf4j
public class McpHttpClient implements McpAppApi {

    /** The newest revision this client was written against. The server answers with the one it speaks. */
    public static final String PROTOCOL_VERSION = "2025-06-18";
    /** A tool result past this is cut. A month of transactions or a long page fits; a whole archive does not belong in a prompt. */
    public static final int RESULT_MAX = 12_000;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration METADATA_TTL = Duration.ofHours(1);
    private static final String ACCEPT = "application/json, text/event-stream";
    private static final String SESSION_HEADER = "Mcp-Session-Id";
    private static final String VERSION_HEADER = "MCP-Protocol-Version";
    private static final String MCP_PATH = "/mcp";
    private static final String METADATA_PATH = "/.well-known/oauth-authorization-server";
    private static final int TOOL_PAGES_MAX = 5;
    private static final int SESSIONS_MAX = 100;
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

    /**
     * What differs from one app to the next.
     *
     * @param label                the app's name in messages and log lines
     * @param clientName           the name the app shows the person on its consent screen and
     *                             in its list of connected apps
     * @param paths                the sign-in paths, or null when the app publishes them
     * @param standardRegistration whether registration also names the grant types, the response
     *                             type and that there is no client secret (RFC 7591). An app
     *                             with a small registration endpoint of its own takes the name
     *                             and the address only
     * @param namesResource        whether the consent address and every token request name the
     *                             MCP endpoint as the resource the token is for (RFC 8707)
     * @param consentExtras        more pairs for the consent address
     * @param alwaysWrites         whether a grant always allows changing things. Otherwise a
     *                             grant allows it when its scope holds {@code write}
     * @param accountField         the field of the first token answer that names the place the
     *                             person connected, or null
     * @param readTools            tools known to read only, for an app that does not mark them
     *                             itself. A tool the app marks read-only counts as well
     * @param readTimeout          how long one answer may take
     */
    public record Profile(String label, String clientName, Paths paths, boolean standardRegistration,
            boolean namesResource, Map<String, String> consentExtras, boolean alwaysWrites, String accountField,
            Set<String> readTools, Duration readTimeout) {}

    public record Paths(String register, String authorize, String token, String revoke) {}

    private final Profile profile;
    private final String app;
    private final String base;
    private final RestClient http;
    private final ObjectMapper mapper;
    /** One MCP session per access token, keyed by the token's hash. */
    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong(1);
    private volatile Endpoints published;
    private volatile long publishedAt;

    private record Session(String id, String protocolVersion) {}

    private record Answer(int status, String sessionId, String contentType, String body) {}

    /** One JSON-RPC answer: a result, or the message of an error. */
    private record Reply(JsonNode result, String error) {}

    /** Where the sign-in steps are sent. {@code revoke} and {@code issuer} may be null. */
    private record Endpoints(String issuer, String register, String authorize, String token, String revoke) {}

    protected McpHttpClient(Profile profile, String url, ObjectMapper mapper) {
        this(profile, url, mapper, RestClient.builder().requestFactory(requestFactory(profile.readTimeout())).build());
    }

    /** For tests, which point it at a server of their own. */
    protected McpHttpClient(Profile profile, String url, ObjectMapper mapper, RestClient http) {
        String clean = url == null ? "" : url.trim();
        this.profile = profile;
        this.app = profile.label();
        this.base = clean.endsWith("/") ? clean.substring(0, clean.length() - 1) : clean;
        this.mapper = mapper;
        this.http = http;
    }

    public static JdkClientHttpRequestFactory requestFactory(Duration readTimeout) {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(readTimeout);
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
        body.put("client_name", profile.clientName());
        body.put("redirect_uris", List.of(redirectUri));
        if (profile.standardRegistration()) {
            body.put("grant_types", List.of("authorization_code", "refresh_token"));
            body.put("response_types", List.of("code"));
            body.put("token_endpoint_auth_method", "none");
        }
        Answer answer = post(endpoints().register(), MediaType.APPLICATION_JSON, mapper.writeValueAsString(body), headers -> {});
        if (answer.status() != 200 && answer.status() != 201) {
            String reason = oauthError(answer.body());
            log.warn("{}'s registration endpoint answered {} ({})", app, answer.status(), reason);
            throw new McpAppException(answer.status() >= 500 ? Kind.FAILED : Kind.REFUSED,
                    app + " refused the registration: " + reason);
        }
        String clientId = text(read(answer.body()), "client_id");
        if (clientId == null || clientId.isBlank()) {
            throw new McpAppException(Kind.FAILED, app + "'s registration answer carried no client id");
        }
        return clientId;
    }

    @Override
    public String authUrl(String clientId, String redirectUri, String state, String codeChallenge, boolean wantsWrite) {
        List<Map.Entry<String, String>> pairs = new ArrayList<>(List.of(
                Map.entry("client_id", clientId),
                Map.entry("redirect_uri", redirectUri),
                Map.entry("response_type", "code"),
                Map.entry("code_challenge", codeChallenge),
                Map.entry("code_challenge_method", "S256"),
                Map.entry("state", state)));
        if (profile.namesResource()) {
            pairs.add(Map.entry("resource", base + MCP_PATH));
        }
        profile.consentExtras().forEach((name, value) -> pairs.add(Map.entry(name, value)));
        return endpoints().authorize() + query(pairs);
    }

    @Override
    public Tokens exchange(String clientId, String redirectUri, String code, String codeVerifier) {
        return token(List.of(
                Map.entry("grant_type", "authorization_code"),
                Map.entry("code", code),
                Map.entry("redirect_uri", redirectUri),
                Map.entry("client_id", clientId),
                Map.entry("code_verifier", codeVerifier)), null);
    }

    @Override
    public Tokens refresh(String clientId, String refreshToken) {
        // An answer without a new refresh token means the one presented stays the one to use
        // (RFC 6749, section 6).
        return token(List.of(
                Map.entry("grant_type", "refresh_token"),
                Map.entry("refresh_token", refreshToken),
                Map.entry("client_id", clientId)), refreshToken);
    }

    private Tokens token(List<Map.Entry<String, String>> fields, String refreshTokenInUse) {
        List<Map.Entry<String, String>> form = new ArrayList<>(fields);
        if (profile.namesResource()) {
            form.add(Map.entry("resource", base + MCP_PATH));
        }
        Answer answer = post(endpoints().token(), MediaType.APPLICATION_FORM_URLENCODED, query(form).substring(1), headers -> {});
        if (answer.status() != 200) {
            String reason = oauthError(answer.body());
            log.warn("{}'s token endpoint answered {} ({})", app, answer.status(), reason);
            // invalid_grant: the refresh token was retired or the connection cut, or a code was
            // presented twice.
            Kind kind = "invalid_grant".equals(reason) ? Kind.UNAUTHORIZED
                    : answer.status() >= 500 ? Kind.FAILED : Kind.REFUSED;
            throw new McpAppException(kind, app + " refused the token request: " + reason);
        }
        JsonNode json = read(answer.body());
        String accessToken = text(json, "access_token");
        String refreshToken = text(json, "refresh_token");
        if (refreshToken == null) {
            refreshToken = refreshTokenInUse;
        }
        if (accessToken == null || refreshToken == null) {
            throw new McpAppException(Kind.FAILED, app + "'s token answer carried no tokens");
        }
        String scope = text(json, "scope");
        boolean write = profile.alwaysWrites()
                || (scope != null && List.of(scope.trim().split("\\s+")).contains("write"));
        String account = profile.accountField() == null ? null : text(json, profile.accountField());
        return new Tokens(accessToken, json.path("expires_in").asLong(3600), refreshToken, write, account);
    }

    @Override
    public boolean revoke(String token) {
        return revoke(null, token);
    }

    @Override
    public boolean revoke(String clientId, String token) {
        try {
            String endpoint = endpoints().revoke();
            if (endpoint == null) {
                log.warn("{} publishes no revoke endpoint", app);
                return false;
            }
            List<Map.Entry<String, String>> form = new ArrayList<>(List.of(Map.entry("token", token)));
            if (clientId != null) {
                form.add(Map.entry("client_id", clientId));
            }
            Answer answer = post(endpoint, MediaType.APPLICATION_FORM_URLENCODED, query(form).substring(1), headers -> {});
            if (answer.status() >= 200 && answer.status() < 300) {
                return true;
            }
            log.warn("{}'s revoke endpoint answered {}", app, answer.status());
            return false;
        } catch (McpAppException e) {
            log.warn("{}'s revoke endpoint did not answer: {}", app, e.kind());
            return false;
        }
    }

    @Override
    public String issuer() {
        return profile.paths() != null ? null : endpoints().issuer();
    }

    /** The sign-in addresses: the fixed ones, or the ones the app publishes, read at most once an hour. */
    private Endpoints endpoints() {
        Paths paths = profile.paths();
        if (paths != null) {
            return new Endpoints(null, base + paths.register(), base + paths.authorize(), base + paths.token(),
                    base + paths.revoke());
        }
        Endpoints known = published;
        if (known != null && System.nanoTime() - publishedAt < METADATA_TTL.toNanos()) {
            return known;
        }
        Answer answer = get(base + METADATA_PATH);
        if (answer.status() != 200) {
            log.warn("{}'s metadata document answered {}", app, answer.status());
            throw new McpAppException(Kind.FAILED, app + " did not say where its sign-in is");
        }
        JsonNode json = read(answer.body());
        Endpoints read = new Endpoints(
                text(json, "issuer"),
                ownAddress(json, "registration_endpoint", true),
                ownAddress(json, "authorization_endpoint", true),
                ownAddress(json, "token_endpoint", true),
                ownAddress(json, "revocation_endpoint", false));
        published = read;
        publishedAt = System.nanoTime();
        return read;
    }

    /** A published address, taken only when it is on the app's own origin. */
    private String ownAddress(JsonNode metadata, String field, boolean required) {
        String address = text(metadata, field);
        if (address == null || address.isBlank()) {
            if (required) {
                throw new McpAppException(Kind.FAILED, app + "'s metadata document has no " + field);
            }
            return null;
        }
        if (!sameOrigin(address)) {
            log.warn("{}'s metadata document names a {} on another host", app, field);
            throw new McpAppException(Kind.FAILED, app + "'s metadata document names an address that is not its own");
        }
        return address;
    }

    private boolean sameOrigin(String address) {
        try {
            URI theirs = URI.create(address);
            URI ours = URI.create(base);
            return Objects.equals(theirs.getScheme(), ours.getScheme())
                    && Objects.equals(theirs.getHost(), ours.getHost())
                    && theirs.getPort() == ours.getPort();
        } catch (IllegalArgumentException e) {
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
                throw new McpAppException(Kind.FAILED, app + " could not list its tools");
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
                        // Only a tool that says it changes nothing, or is known not to, is
                        // taken as one that reads.
                        annotations.path("readOnlyHint").asBoolean(false) || profile.readTools().contains(name)));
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
            throw new McpAppException(Kind.UNAUTHORIZED, app + " no longer accepts this connection");
        }
        if (answer.status() < 200 || answer.status() >= 300) {
            log.warn("{} answered {} to {}", app, answer.status(), method);
            throw new McpAppException(Kind.FAILED, app + " answered " + answer.status());
        }
        return reply(answer, id);
    }

    private Session open(String accessToken, String key) {
        long id = ids.getAndIncrement();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", PROTOCOL_VERSION);
        params.put("capabilities", Map.of());
        params.put("clientInfo", Map.of("name", profile.clientName(), "version", "1"));
        Answer answer = mcp(accessToken, null, request(id, "initialize", params));
        if (answer.status() == 401) {
            throw new McpAppException(Kind.UNAUTHORIZED, app + " no longer accepts this connection");
        }
        if (answer.status() < 200 || answer.status() >= 300) {
            log.warn("{} answered {} to initialize", app, answer.status());
            throw new McpAppException(Kind.FAILED, app + " answered " + answer.status());
        }
        Reply reply = reply(answer, id);
        if (reply.error() != null) {
            throw new McpAppException(Kind.FAILED, app + " refused to open an MCP session");
        }
        String version = text(reply.result(), "protocolVersion");
        Session session = new Session(answer.sessionId(), version == null ? PROTOCOL_VERSION : version);

        Map<String, Object> ready = new LinkedHashMap<>();
        ready.put("jsonrpc", "2.0");
        ready.put("method", "notifications/initialized");
        Answer acknowledged = mcp(accessToken, session, mapper.writeValueAsString(ready));
        if (acknowledged.status() >= 400) {
            log.warn("{} answered {} to notifications/initialized", app, acknowledged.status());
            throw new McpAppException(Kind.FAILED, app + " did not accept the MCP session");
        }
        if (sessions.size() >= SESSIONS_MAX) {
            // Access tokens last hours at most and each brings a session. Old ones are of no use.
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
        return post(base + MCP_PATH, MediaType.APPLICATION_JSON, json, headers -> {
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
            throw new McpAppException(Kind.FAILED, app + "'s answer could not be read", e);
        }
        if (message == null) {
            throw new McpAppException(Kind.FAILED, app + " sent no answer to the request");
        }
        if (message.has("error")) {
            String text = text(message.path("error"), "message");
            return new Reply(null, text == null ? app + " refused the request" : text);
        }
        return new Reply(message.path("result"), null);
    }

    // ---- plumbing ----

    private Answer post(String address, MediaType contentType, String body, Consumer<HttpHeaders> headers) {
        return send(address, () -> http.post().uri(URI.create(address))
                .contentType(contentType)
                .headers(headers)
                .body(body)
                .exchange((request, response) -> answer(response)));
    }

    private Answer get(String address) {
        return send(address, () -> http.get().uri(URI.create(address))
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> answer(response)));
    }

    private static Answer answer(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
            throws java.io.IOException {
        MediaType type = response.getHeaders().getContentType();
        return new Answer(
                response.getStatusCode().value(),
                response.getHeaders().getFirst(SESSION_HEADER),
                type == null ? "" : type.toString(),
                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private Answer send(String address, java.util.function.Supplier<Answer> call) {
        try {
            return call.get();
        } catch (ResourceAccessException e) {
            boolean unreachable = neverConnected(e);
            log.warn("{} did not answer {} ({})", app, path(address), unreachable ? "could not connect" : "timed out or cut");
            throw new McpAppException(unreachable ? Kind.UNREACHABLE : Kind.FAILED, app + " did not answer", e);
        } catch (McpAppException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new McpAppException(Kind.FAILED, "The request to " + app + " could not be sent", e);
        }
    }

    /** The path of an address, for a log line that must not carry a query. */
    private static String path(String address) {
        try {
            return URI.create(address).getPath();
        } catch (IllegalArgumentException e) {
            return "?";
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
            throw new McpAppException(Kind.FAILED, app + "'s answer could not be read", e);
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
