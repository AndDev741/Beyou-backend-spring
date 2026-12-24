package beyou.beyouapp.backend.mcp.oauth;

import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The addresses written into the OAuth documents. A client compares them with the address it was
 * given, so they have to be the public ones, and this server only sees the inside of the proxy
 * chain.
 *
 * <p>{@code mcp.public-url} settles the origin when it is set. Otherwise it is read off the
 * request: the Host header, which every proxy in front passes on, and https whenever the
 * deployment says its cookies are https-only ({@code cookie.secure}), because TLS ends in front of
 * this process and what arrives here is plain http.
 *
 * <p>The issuer is the bare origin and carries no path. An issuer with a path makes a client build
 * the discovery address by inserting that path after {@code /.well-known/...}, which several get
 * wrong.
 */
@Component
public class McpUrls {

    public static final String MCP_PATH = "/mcp";
    static final String PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource";
    static final String AUTHORIZATION_SERVER = "/.well-known/oauth-authorization-server";

    /** A host and an optional port: nothing that could break out of a header or a JSON string. */
    private static final Pattern HOST =
            Pattern.compile("[A-Za-z0-9.\\-]+(:[0-9]{1,5})?|\\[[0-9A-Fa-f:.]+](:[0-9]{1,5})?");

    private final String configured;
    private final String contextPath;
    private final String frontendUrl;
    private final boolean behindTls;

    public McpUrls(@Value("${mcp.public-url:}") String configured,
            @Value("${server.servlet.context-path:}") String contextPath,
            @Value("${frontend.url}") String frontendUrl,
            @Value("${cookie.secure}") boolean behindTls) {
        this.configured = stripSlash(configured.trim());
        this.contextPath = stripSlash(contextPath.trim());
        this.frontendUrl = stripSlash(frontendUrl.trim());
        this.behindTls = behindTls;
    }

    /** The origin the outside world reaches this server on, which is also the OAuth issuer. */
    public String issuer(HttpServletRequest request) {
        if (!configured.isEmpty()) {
            return configured;
        }
        String host = request.getHeader("Host");
        if (host == null || !HOST.matcher(host).matches()) {
            host = "localhost";
        }
        return scheme(request) + "://" + host.toLowerCase(Locale.ROOT);
    }

    private String scheme(HttpServletRequest request) {
        if (behindTls) {
            return "https";
        }
        String forwarded = request.getHeader("X-Forwarded-Proto");
        if (forwarded != null && forwarded.split(",")[0].trim().equalsIgnoreCase("https")) {
            return "https";
        }
        return "https".equals(request.getScheme()) ? "https" : "http";
    }

    /** A route of this API from outside: {@code /mcp} becomes {@code https://api.example/api/v1/mcp}. */
    public String api(HttpServletRequest request, String path) {
        return issuer(request) + contextPath + path;
    }

    public String mcp(HttpServletRequest request) {
        return api(request, MCP_PATH);
    }

    /** RFC 9728: the document that belongs to the MCP address, its path inserted after the well-known part. */
    public String resourceMetadata(HttpServletRequest request) {
        return issuer(request) + PROTECTED_RESOURCE + mcpPath();
    }

    /** The path of the MCP endpoint on this host. */
    String mcpPath() {
        return contextPath + MCP_PATH;
    }

    /** The consent page. It lives in the web app, because that is where people sign in. */
    public String consentPage() {
        return frontendUrl + "/oauth/authorize";
    }

    public String webApp() {
        return frontendUrl;
    }

    private static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
