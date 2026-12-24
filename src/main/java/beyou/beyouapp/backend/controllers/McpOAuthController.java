package beyou.beyouapp.backend.controllers;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.mcp.oauth.McpOAuthService;
import beyou.beyouapp.backend.mcp.oauth.McpUrls;
import beyou.beyouapp.backend.mcp.oauth.OAuthDto;
import beyou.beyouapp.backend.mcp.oauth.OAuthException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

/**
 * The calls an agent makes by itself, with no browser and no session: register, trade a code or a
 * refresh token, hand a token back. Public, bounded per address by the rate limiter.
 *
 * <p>The consent page is not here. A person looks at it, so the web app serves it and talks to
 * {@link McpAgentsController}, which needs their session.
 */
@RestController
@RequestMapping("/oauth")
@RequiredArgsConstructor
public class McpOAuthController {

    private final McpOAuthService oauth;
    private final McpUrls urls;

    @PostMapping(path = "/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OAuthDto.Registered> register(@RequestBody OAuthDto.Registration request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(oauth.register(request));
    }

    @PostMapping(path = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<OAuthDto.Tokens> token(@RequestParam(name = "grant_type", defaultValue = "") String grantType,
            @RequestParam(required = false) String code,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "code_verifier", required = false) String codeVerifier,
            @RequestParam(name = "refresh_token", required = false) String refreshToken,
            @RequestParam(required = false) String resource,
            HttpServletRequest request) {
        if (resource != null && !isThisServer(resource, request)) {
            throw OAuthException.invalidTarget("this server only issues tokens for " + urls.mcp(request));
        }
        OAuthDto.Tokens tokens = switch (grantType) {
            case "authorization_code" -> oauth.exchange(code, clientId, redirectUri, codeVerifier);
            case "refresh_token" -> oauth.refresh(refreshToken, clientId);
            case "" -> throw OAuthException.invalidRequest("grant_type is required");
            default -> throw OAuthException.unsupportedGrantType(
                    "grant_type must be authorization_code or refresh_token");
        };
        // RFC 6749, section 5.1: an answer carrying tokens is never stored along the way.
        return ResponseEntity.ok().header("Cache-Control", "no-store").header("Pragma", "no-cache").body(tokens);
    }

    @PostMapping(path = "/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Void> revoke(@RequestParam(required = false) String token) {
        oauth.revoke(token);
        return ResponseEntity.ok().build();
    }

    /** RFC 8707. The tokens only ever open one resource, so a client naming another one is told. */
    private boolean isThisServer(String resource, HttpServletRequest request) {
        String asked = resource.endsWith("/") ? resource.substring(0, resource.length() - 1) : resource;
        return asked.equalsIgnoreCase(urls.mcp(request)) || asked.equalsIgnoreCase(urls.issuer(request));
    }

    /** Every refusal leaves as RFC 6749, section 5.2 describes it: a 400 with a code a client can act on. */
    @ExceptionHandler(OAuthException.class)
    public ResponseEntity<OAuthDto.Error> refused(OAuthException e) {
        return ResponseEntity.badRequest().header("Cache-Control", "no-store")
                .body(new OAuthDto.Error(e.getError(), e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<OAuthDto.Error> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest()
                .body(new OAuthDto.Error("invalid_client_metadata", "the body is not a JSON client registration"));
    }
}
