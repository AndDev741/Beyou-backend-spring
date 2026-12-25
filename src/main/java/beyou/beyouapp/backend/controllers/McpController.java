package beyou.beyouapp.backend.controllers;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.mcp.McpServer;
import beyou.beyouapp.backend.mcp.oauth.McpOAuthService.Access;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;

/**
 * Where outside agents come in: the MCP endpoint, over Streamable HTTP. {@code McpAccessFilter} has
 * already traded the token for the account and what the person allowed.
 */
@RestController
@RequestMapping("/mcp")
@SecurityRequirement(name = "agentToken")
@RequiredArgsConstructor
public class McpController {

    private final McpServer server;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> message(@RequestBody String body,
            @RequestHeader(name = "MCP-Protocol-Version", required = false) String protocolVersion,
            @RequestHeader(name = "Mcp-Method", required = false) String method,
            @RequestHeader(name = "Mcp-Name", required = false) String name,
            Authentication authentication) {
        McpServer.Reply reply = server.handle(body, new McpServer.Headers(protocolVersion, method, name),
                (User) authentication.getPrincipal(), (Access) authentication.getDetails());
        var response = ResponseEntity.status(reply.status()).header("Cache-Control", "no-store");
        return reply.body() == null ? response.build()
                : response.contentType(MediaType.APPLICATION_JSON).body(reply.body());
    }

    /** No stream to listen on and no session to end. The spec's answer to both is 405. */
    @RequestMapping(method = {RequestMethod.GET, RequestMethod.DELETE})
    public ResponseEntity<Void> noStream() {
        return ResponseEntity.status(405).header("Allow", "POST").build();
    }
}
