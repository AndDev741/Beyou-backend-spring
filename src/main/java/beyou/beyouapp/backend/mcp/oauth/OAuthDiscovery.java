package beyou.beyouapp.backend.mcp.oauth;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.stereotype.Component;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;

/**
 * The two documents an agent reads before it knows anything else: RFC 9728, which names the server
 * that issues tokens for {@code /mcp}, and RFC 8414, which says where to register, ask and trade.
 *
 * <p>The RFCs fix their address at the root of the host, {@code /.well-known/...}, and this
 * application lives under a context path ({@code /api/v1}). No controller or filter ever sees a
 * request outside that path, so the documents are answered one step earlier, by a valve on
 * Tomcat's engine. It handles these addresses and passes everything else on untouched.
 *
 * <p>Open to everyone and to every origin by design: they describe the door and open nothing.
 */
@Component
@RequiredArgsConstructor
public class OAuthDiscovery implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {

    private final McpUrls urls;
    private final ObjectMapper mapper;

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        factory.addEngineValves(new DiscoveryValve());
    }

    /** The document at an address on this host, or null when the address is not one of ours. */
    Map<String, Object> document(String path, HttpServletRequest request) {
        if (path.equals(McpUrls.PROTECTED_RESOURCE) || path.equals(McpUrls.PROTECTED_RESOURCE + urls.mcpPath())) {
            Map<String, Object> resource = new LinkedHashMap<>();
            resource.put("resource", urls.mcp(request));
            resource.put("authorization_servers", List.of(urls.issuer(request)));
            resource.put("bearer_methods_supported", List.of("header"));
            resource.put("resource_name", "Beyou");
            return resource;
        }
        // Some clients insert the path of the MCP address here as well. The answer is the same document.
        if (path.equals(McpUrls.AUTHORIZATION_SERVER) || path.equals(McpUrls.AUTHORIZATION_SERVER + urls.mcpPath())) {
            Map<String, Object> server = new LinkedHashMap<>();
            server.put("issuer", urls.issuer(request));
            server.put("authorization_endpoint", urls.consentPage());
            server.put("token_endpoint", urls.api(request, "/oauth/token"));
            server.put("registration_endpoint", urls.api(request, "/oauth/register"));
            server.put("revocation_endpoint", urls.api(request, "/oauth/revoke"));
            server.put("response_types_supported", List.of("code"));
            server.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
            server.put("code_challenge_methods_supported", List.of("S256"));
            server.put("token_endpoint_auth_methods_supported", List.of("none"));
            server.put("revocation_endpoint_auth_methods_supported", List.of("none"));
            server.put("authorization_response_iss_parameter_supported", true);
            return server;
        }
        return null;
    }

    private final class DiscoveryValve extends ValveBase {

        DiscoveryValve() {
            super(true); // passes async requests (the assistant's stream) through
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            String path = request.getRequestURI();
            Map<String, Object> document = path == null || !path.startsWith("/.well-known/")
                    ? null : document(path, request);
            if (document == null) {
                getNext().invoke(request, response);
                return;
            }
            response.setHeader("Access-Control-Allow-Origin", "*");
            switch (request.getMethod()) {
                case "GET", "HEAD" -> {
                    response.setContentType("application/json");
                    response.getOutputStream().write(mapper.writeValueAsBytes(document));
                }
                case "OPTIONS" -> {
                    response.setHeader("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
                    response.setHeader("Access-Control-Allow-Headers", "*");
                    response.setStatus(HttpServletResponse.SC_NO_CONTENT);
                }
                default -> response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            }
        }
    }
}
