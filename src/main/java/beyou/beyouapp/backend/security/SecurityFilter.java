package beyou.beyouapp.backend.security;

import beyou.beyouapp.backend.exceptions.ApiErrorResponse;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.exceptions.security.JwtNotFoundException;
import beyou.beyouapp.backend.monitoring.UserActivityTracker;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

@Component
public class SecurityFilter extends OncePerRequestFilter {
    @Autowired
    TokenService tokenService;

    @Autowired
    UserRepository userRepository;

    @Autowired
    UserActivityTracker userActivityTracker;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @SuppressWarnings("null")
    @Override
    public void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        // Strip the servlet context-path (e.g. /api/v1) so the bypass list works
        // regardless of versioning. Done manually because getServletPath() returns
        // an empty string under MockMvc, breaking integration tests.
        //
        // WARNING: this bypass list and SecurityConfig's permitAll list are two separate
        // lists of the same thing, and nothing checks that they agree. This one runs
        // first, so a path that is permitAll'd there but missing here is NOT public: the
        // filter answers 401 before authorization is ever consulted, and the endpoint
        // looks broken rather than protected. Adding a public endpoint means editing
        // both. They are not merged because the matching differs per entry — some are
        // exact, some are prefixes — and quietly widening one of those while refactoring
        // is how an endpoint stops being protected.
        String requestURI = stripContextPath(request);

        if(
            requestURI.equals("/auth/login") ||
            requestURI.equals("/auth/register") ||
            requestURI.startsWith("/auth/refresh")||
            requestURI.startsWith("/auth/google") ||
            requestURI.equals("/auth/apple/mobile") ||
            requestURI.startsWith("/auth/logout") ||
            requestURI.equals("/auth/forgot-password") ||
            requestURI.startsWith("/auth/reset-password") ||
            requestURI.equals("/auth/verify-email") ||
            requestURI.equals("/auth/resend-verification") ||
            isPublicOidcPath(requestURI) ||
            // The unsubscribe link's endpoint. It carries its own proof of ownership in
            // the request body, and its whole purpose is to work for someone who cannot
            // sign in.
            requestURI.equals("/notification/unsubscribe") ||
            // Outside agents. /mcp takes its own token and never a JWT: McpAccessFilter is the whole
            // check there. The three /oauth calls are how an agent gets that token.
            requestURI.equals("/mcp") ||
            requestURI.equals("/oauth/register") ||
            requestURI.equals("/oauth/token") ||
            requestURI.equals("/oauth/revoke") ||
            (requestURI.startsWith("/docs") && !requestURI.startsWith("/docs/admin")) ||
            requestURI.startsWith("/actuator") ||
            (requestURI.startsWith("/user/photo") && request.getMethod().equals("GET")) ||
            // The book reader's file. pdf.js fetches it in byte ranges over hours and cannot
            // renew a JWT, so the URL carries an HMAC instead; NotebookBookService refuses
            // anything without a live signature for the row's owner. Reads only, and only this
            // prefix: every other /notebook route keeps the JWT. HEAD as well, which pdf.js may
            // send for the size before its first range.
            (requestURI.startsWith("/notebook/book-files/")
                    && (request.getMethod().equals("GET") || request.getMethod().equals("HEAD")))
        ){
            filterChain.doFilter(request, response);
            return;
        }

        try{
            String authorizationHeader = recoverTokenFromHeader(request);
            
            if(authorizationHeader != null){
                if(authorizationHeader.length() < 7 || !authorizationHeader.startsWith("Bearer")){
                    setResponseAsUnatuhorized(response, ErrorKey.AUTH_HEADER_INVALID, "Invalid Authorization header");
                    return;
                }

                String token = authorizationHeader.substring(7).trim();
                ResponseEntity<String> tokenValidationResponse = tokenService.validateToken(token);

                if(tokenValidationResponse.getStatusCode().is4xxClientError()){
                    setResponseAsUnatuhorized(response, ErrorKey.JWT_INVALID, "Invalid JWT Token");
                    return;
                }
                
                String userEmail = tokenValidationResponse.getBody();
                Optional<User> userOptional = userRepository.findByEmail(userEmail);

                if(userOptional.isPresent()){
                    User user = userOptional.get();
                    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    userActivityTracker.touch(user.getId());
                }else{
                    setResponseAsUnatuhorized(response, ErrorKey.USER_NOT_FOUND, "User not found for the provided JWT");
                    return;
                }
            }
            filterChain.doFilter(request, response);

        }catch(JwtNotFoundException e){
            setResponseAsUnatuhorized(response, ErrorKey.JWT_NOT_FOUND, e.getMessage());
            return;
        }
    }

    private void setResponseAsUnatuhorized(HttpServletResponse response, ErrorKey errorKey, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiErrorResponse body = new ApiErrorResponse(errorKey.name(), message, null);
        response.getWriter().write(objectMapper.writeValueAsString(body));
        response.getWriter().flush();
        SecurityContextHolder.clearContext();
    }

    private static String stripContextPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    public String recoverTokenFromHeader(HttpServletRequest request){
        return Optional.ofNullable(request.getHeader("authorization"))
            .orElseThrow(() -> new JwtNotFoundException("JWT not Found in authorization header"));
    }

    /**
     * Whether a federated sign-in path is one of the public ones.
     *
     * <p>Written as a positive allowlist of exact shapes rather than
     * {@code startsWith("/auth/oidc")}, because {@code /auth/oidc/<slug>/link} must stay
     * authenticated: the session is the whole proof that whoever is attaching a second
     * external identity to an account is already inside it. A prefix check here would
     * make it public, and the SecurityConfig side would never notice — it has its own
     * single-star pattern for the same reason.
     *
     * <p>Default-deny, so a path added under /auth/oidc/ later is protected until
     * somebody deliberately lists it. Only three shapes pass:
     * {@code /auth/oidc/providers}, {@code /auth/oidc/<slug>} and
     * {@code /auth/oidc/<slug>/mobile}.
     */
    static boolean isPublicOidcPath(String requestURI) {
        String prefix = "/auth/oidc/";
        if (!requestURI.startsWith(prefix)) {
            return false;
        }
        String rest = requestURI.substring(prefix.length());
        if (rest.isEmpty()) {
            return false;
        }
        int slash = rest.indexOf('/');
        if (slash < 0) {
            // /auth/oidc/providers, and /auth/oidc/<slug> for the web login.
            return true;
        }
        return rest.substring(slash + 1).equals("mobile");
    }
}
