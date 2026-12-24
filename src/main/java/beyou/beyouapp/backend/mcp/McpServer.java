package beyou.beyouapp.backend.mcp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import beyou.beyouapp.backend.mcp.McpToolCatalog.App;
import beyou.beyouapp.backend.mcp.McpToolCatalog.Entry;
import beyou.beyouapp.backend.mcp.oauth.McpOAuthService.Access;
import beyou.beyouapp.backend.user.User;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The Model Context Protocol, the part a server that only offers tools has to speak: one JSON-RPC
 * message in, one JSON answer out, no session and no stream.
 *
 * <p><b>Two eras on one address.</b> Until revision 2025-11-25 a client opens with
 * {@code initialize}. Since 2026-07-28 there is no handshake: every request carries its version in
 * {@code _meta} and mirrors part of itself in headers. The spec lets a server answer both, telling
 * them apart by that {@code _meta}, and clients of both kinds are out there. Nothing had to be kept
 * between requests in either case, so there is no {@code Mcp-Session-Id}.
 *
 * <p><b>Written by hand</b>, like the MCP client in {@code domain/connections/mcp}. The SDK's
 * stateless server holds one list of tools for everybody, and here the list depends on what each
 * person allowed and connected.
 */
@Service
public class McpServer {

    static final String MODERN = "2026-07-28";
    /** Newest first: the first one is what a client asking for an unknown version is offered. */
    static final List<String> LEGACY = List.of("2025-11-25", "2025-06-18", "2025-03-26");
    private static final List<String> SUPPORTED = Stream.concat(Stream.of(MODERN), LEGACY.stream()).toList();

    private static final String META_VERSION = "io.modelcontextprotocol/protocolVersion";
    private static final String META_SERVER = "io.modelcontextprotocol/serverInfo";

    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int HEADER_MISMATCH = -32020;
    private static final int UNSUPPORTED_VERSION = -32022;

    /** How long a client may keep the tool list. Short: connecting an app in Beyou changes it. */
    private static final int LIST_TTL_MS = 60_000;

    /** The headers that mirror the message (Streamable HTTP, request metadata). Null when not sent. */
    public record Headers(String protocolVersion, String method, String name) {
    }

    /** An HTTP answer. A null body is an answer without one. */
    public record Reply(int status, Object body) {
    }

    private final McpToolRunner tools;
    private final ObjectMapper mapper;
    private final String instructions;
    private final Map<String, Object> serverInfo;

    public McpServer(McpToolRunner tools, ObjectMapper mapper,
            @Value("classpath:/prompts/mcpInstructions.md") Resource instructions,
            @Value("${frontend.url}") String webApp) throws IOException {
        this.tools = tools;
        this.mapper = mapper;
        this.instructions = instructions.getContentAsString(StandardCharsets.UTF_8).strip();
        this.serverInfo = Map.of("name", "beyou", "title", "Beyou", "version", "1.0.0", "websiteUrl", webApp);
    }

    public Reply handle(String body, Headers headers, User user, Access access) {
        JsonNode message;
        try {
            message = mapper.readTree(body);
        } catch (JacksonException e) {
            return error(400, null, PARSE_ERROR, "The body is not JSON", null);
        }
        if (message == null || !message.isObject() || !"2.0".equals(text(message, "jsonrpc"))) {
            return error(400, null, INVALID_REQUEST, "Send one JSON-RPC 2.0 message per request", null);
        }
        String method = text(message, "method");
        JsonNode id = message.get("id");
        if (method == null) {
            // An answer to a request of ours. This server sends none, so there is nothing to match.
            return message.has("result") || message.has("error") ? new Reply(202, null)
                    : error(400, id, INVALID_REQUEST, "method is missing", null);
        }
        if (id == null) {
            return new Reply(202, null); // a notification
        }
        if (!id.isString() && !id.isNumber()) {
            return error(400, null, INVALID_REQUEST, "id must be a string or a number", null);
        }

        JsonNode params = message.path("params");
        String declared = text(params.path("_meta"), META_VERSION);
        if (declared != null) {
            Reply refused = checkModern(id, method, params, declared, headers);
            return refused != null ? refused : modern(id, method, params, user, access);
        }
        if (headers.protocolVersion() != null && !LEGACY.contains(headers.protocolVersion())
                && !method.equals("initialize")) {
            return MODERN.equals(headers.protocolVersion())
                    ? error(400, id, INVALID_PARAMS, "params._meta[\"" + META_VERSION + "\"] is missing", null)
                    : unsupported(id, headers.protocolVersion());
        }
        return legacy(id, method, params, user, access);
    }

    // ---- the two eras ----

    private Reply modern(JsonNode id, String method, JsonNode params, User user, Access access) {
        return switch (method) {
            case "server/discover" -> {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("supportedVersions", SUPPORTED);
                result.put("capabilities", Map.of("tools", Map.of()));
                result.put("instructions", instructions);
                yield complete(id, cacheable(result));
            }
            case "tools/list" -> complete(id, cacheable(toolList(user, access)));
            case "tools/call" -> {
                Map<String, Object> result = callTool(params, user, access);
                yield result == null ? unknownTool(400, id, params) : complete(id, result);
            }
            default -> error(404, id, METHOD_NOT_FOUND, "Method not found: " + method, null);
        };
    }

    private Reply legacy(JsonNode id, String method, JsonNode params, User user, Access access) {
        return switch (method) {
            case "initialize" -> {
                String asked = text(params, "protocolVersion");
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("protocolVersion", LEGACY.contains(asked) ? asked : LEGACY.getFirst());
                result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
                result.put("serverInfo", serverInfo);
                result.put("instructions", instructions);
                yield ok(id, result);
            }
            case "ping" -> ok(id, Map.of());
            case "tools/list" -> ok(id, toolList(user, access));
            case "tools/call" -> {
                Map<String, Object> result = callTool(params, user, access);
                yield result == null ? unknownTool(200, id, params) : ok(id, result);
            }
            default -> error(200, id, METHOD_NOT_FOUND, "Method not found: " + method, null);
        };
    }

    /** The version has to be ours and the headers have to say what the body says. Null when they do. */
    private Reply checkModern(JsonNode id, String method, JsonNode params, String declared, Headers headers) {
        if (!declared.equals(headers.protocolVersion())) {
            return mismatch(id, "MCP-Protocol-Version", headers.protocolVersion(), declared);
        }
        if (!MODERN.equals(declared)) {
            return unsupported(id, declared);
        }
        if (!method.equals(headers.method())) {
            return mismatch(id, "Mcp-Method", headers.method(), method);
        }
        String name = text(params, "name");
        if (method.equals("tools/call") && name != null && !name.equals(decoded(headers.name()))) {
            return mismatch(id, "Mcp-Name", headers.name(), name);
        }
        return null;
    }

    /** A header value that is not plain ASCII travels as {@code =?base64?...?=}. */
    private static String decoded(String header) {
        if (header == null || !header.startsWith("=?base64?") || !header.endsWith("?=") || header.length() < 11) {
            return header;
        }
        try {
            return new String(Base64.getDecoder().decode(header.substring(9, header.length() - 2)),
                    StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return header;
        }
    }

    // ---- tools ----

    private Map<String, Object> toolList(User user, Access access) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tools", tools.offered(user, access).stream().map(McpServer::describe).toList());
        return result;
    }

    private static Map<String, Object> describe(Entry entry) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", entry.name());
        tool.put("title", entry.title());
        tool.put("description", entry.description());
        tool.put("inputSchema", entry.inputSchema());
        Map<String, Object> hints = new LinkedHashMap<>();
        hints.put("title", entry.title());
        hints.put("readOnlyHint", entry.readOnly());
        hints.put("destructiveHint", entry.destructive());
        hints.put("openWorldHint", entry.app() != App.BEYOU);
        tool.put("annotations", hints);
        return tool;
    }

    /** Null when there is no such tool. A call that failed is a result too, marked as an error. */
    private Map<String, Object> callTool(JsonNode params, User user, Access access) {
        String name = text(params, "name");
        if (name == null) {
            return null;
        }
        JsonNode arguments = params.path("arguments");
        return tools.call(user, access, name, arguments.isObject() ? arguments.toString() : "{}")
                .map(outcome -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("content", List.of(Map.of("type", "text", "text", outcome.text())));
                    result.put("isError", outcome.error());
                    return result;
                })
                .orElse(null);
    }

    // ---- answers ----

    private Map<String, Object> cacheable(Map<String, Object> result) {
        result.put("ttlMs", LIST_TTL_MS);
        result.put("cacheScope", "private");
        return result;
    }

    private Reply complete(JsonNode id, Map<String, Object> result) {
        result.put("resultType", "complete");
        result.put("_meta", Map.of(META_SERVER, serverInfo));
        return ok(id, result);
    }

    private static Reply ok(JsonNode id, Map<String, Object> result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("result", result);
        return new Reply(200, body);
    }

    private static Reply unknownTool(int status, JsonNode id, JsonNode params) {
        String name = text(params, "name");
        return error(status, id, INVALID_PARAMS, name == null ? "params.name is missing" : "Unknown tool: " + name, null);
    }

    private static Reply unsupported(JsonNode id, String requested) {
        return error(400, id, UNSUPPORTED_VERSION, "Unsupported protocol version",
                Map.of("supported", SUPPORTED, "requested", requested));
    }

    private static Reply mismatch(JsonNode id, String header, String sent, String expected) {
        return error(400, id, HEADER_MISMATCH, sent == null ? "The " + header + " header is missing"
                : header + " says \"" + sent + "\" and the body says \"" + expected + "\"", null);
    }

    private static Reply error(int status, JsonNode id, int code, String message, Object data) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        if (data != null) {
            error.put("data", data);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("error", error);
        return new Reply(status, body);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.stringValue() : null;
    }
}
