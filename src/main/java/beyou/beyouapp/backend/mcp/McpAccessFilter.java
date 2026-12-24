package beyou.beyouapp.backend.mcp;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import beyou.beyouapp.backend.mcp.oauth.McpOAuthService;
import beyou.beyouapp.backend.mcp.oauth.McpUrls;
import beyou.beyouapp.backend.monitoring.UserActivityTracker;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/**
 * Lets an outside agent into {@code /mcp} with the access token {@link McpOAuthService} gave it,
 * and nowhere else.
 *
 * <p>It only ever looks at {@code /mcp}, and {@code SecurityFilter} skips exactly that path, so the
 * two credentials never cross: an agent's token is no JWT and opens no other route, and a session's
 * JWT is not a token here.
 *
 * <p>Without a valid token the answer is the 401 the MCP authorization spec asks for, naming the
 * document that says where to get one. That header is what makes a client start the sign-in.
 */
@Component
@RequiredArgsConstructor
public class McpAccessFilter extends OncePerRequestFilter {

    /** The authority {@code SecurityConfig} asks for on {@code /mcp}. Nothing else grants it. */
    public static final String AUTHORITY = "MCP_AGENT";
    private static final String BEARER = "Bearer ";

    private final McpOAuthService oauth;
    private final McpUrls urls;
    private final UserRepository users;
    private final UserActivityTracker activity;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isMcp(request);
    }

    /** By hand and not through getServletPath(), which is empty under MockMvc. */
    private static boolean isMcp(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        String path = context != null && !context.isEmpty() && uri.startsWith(context)
                ? uri.substring(context.length()) : uri;
        return path.equals(McpUrls.MCP_PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = bearer(request);
        Optional<McpOAuthService.Access> access = oauth.authenticate(token);
        Optional<User> user = access.flatMap(found -> users.findById(found.userId()));
        if (user.isEmpty()) {
            refuse(request, response, !token.isEmpty());
            return;
        }
        var authentication = new UsernamePasswordAuthenticationToken(user.get(), null,
                List.of(new SimpleGrantedAuthority(AUTHORITY)));
        authentication.setDetails(access.get());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        activity.touch(user.get().getId());
        chain.doFilter(request, response);
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, boolean sentOne) throws IOException {
        // invalid_token tells the client to refresh; without it, to sign in.
        response.setHeader("WWW-Authenticate", "Bearer " + (sentOne ? "error=\"invalid_token\", " : "")
                + "resource_metadata=\"" + urls.resourceMetadata(request) + "\"");
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + (sentOne ? "invalid_token" : "unauthorized")
                + "\",\"error_description\":\"Sign in to Beyou to use this server\"}");
    }

    /** Empty when none was sent, which is checked like any other token and matches none. */
    private static String bearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return "";
        }
        return header.substring(BEARER.length()).trim();
    }
}
