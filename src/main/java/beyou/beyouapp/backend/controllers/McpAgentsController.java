package beyou.beyouapp.backend.controllers;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.mcp.OutsideAppsOf;
import beyou.beyouapp.backend.mcp.oauth.McpOAuthService;
import beyou.beyouapp.backend.mcp.oauth.McpOAuthService.Authorization;
import beyou.beyouapp.backend.mcp.oauth.McpUrls;
import beyou.beyouapp.backend.mcp.oauth.OAuthDto;
import beyou.beyouapp.backend.mcp.oauth.OAuthException;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import beyou.beyouapp.backend.user.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * The person's side of a connected agent: the consent page and the list of agents they let in.
 *
 * <p>Every route needs the session's JWT. That matters more here than anywhere: an agent's own
 * token opens {@code /mcp} and nothing else, so it can never approve another agent, or itself with
 * more rights.
 *
 * <p>The web app serves {@code /oauth/authorize} and passes its query string on untouched, which is
 * why the parameters keep their OAuth names.
 */
@RestController
@RequestMapping("/connections/agents")
@RequiredArgsConstructor
public class McpAgentsController {

    private final McpOAuthService oauth;
    private final McpUrls urls;
    private final OutsideAppsOf outsideApps;
    private final AuthenticatedUser authenticatedUser;

    @GetMapping
    public OAuthDto.Agents agents(HttpServletRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        return new OAuthDto.Agents(urls.mcp(request), oauth.agents(user.getId()));
    }

    @DeleteMapping("/{id}")
    public OAuthDto.Agents disconnect(@PathVariable UUID id, HttpServletRequest request) {
        oauth.disconnect(authenticatedUser.getAuthenticatedUser().getId(), id);
        return agents(request);
    }

    @GetMapping("/authorize")
    public OAuthDto.Consent consent(@RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "response_type", required = false) String responseType,
            @RequestParam(name = "code_challenge", required = false) String codeChallenge,
            @RequestParam(name = "code_challenge_method", required = false) String codeChallengeMethod,
            @RequestParam(required = false) String state) {
        User user = authenticatedUser.getAuthenticatedUser();
        return oauth.consent(new Authorization(clientId, redirectUri, responseType, codeChallenge,
                codeChallengeMethod, state), outsideApps.names(user));
    }

    @PostMapping("/authorize")
    public OAuthDto.Redirect decide(@RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "response_type", required = false) String responseType,
            @RequestParam(name = "code_challenge", required = false) String codeChallenge,
            @RequestParam(name = "code_challenge_method", required = false) String codeChallengeMethod,
            @RequestParam(required = false) String state,
            @RequestBody @Valid OAuthDto.Decision decision, HttpServletRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        Authorization asked = new Authorization(clientId, redirectUri, responseType, codeChallenge,
                codeChallengeMethod, state);
        String issuer = urls.issuer(request);
        return new OAuthDto.Redirect(decision.approve()
                ? oauth.approve(user.getId(), asked, Boolean.TRUE.equals(decision.write()),
                        Boolean.TRUE.equals(decision.outsideApps()), issuer)
                : oauth.deny(asked, issuer));
    }

    /** A request the consent page cannot act on. The person reads why, and nothing is redirected. */
    @ExceptionHandler(OAuthException.class)
    public ResponseEntity<OAuthDto.Error> refused(OAuthException e) {
        return ResponseEntity.badRequest().body(new OAuthDto.Error(e.getError(), e.getMessage()));
    }
}
