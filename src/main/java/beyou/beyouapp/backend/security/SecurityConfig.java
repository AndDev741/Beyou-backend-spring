package beyou.beyouapp.backend.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import beyou.beyouapp.backend.mcp.McpAccessFilter;
import jakarta.servlet.DispatcherType;


@Configuration
@EnableWebSecurity
public class SecurityConfig {
    @Autowired
    SecurityFilter securityFilter;

    @Autowired
    DocsImportSecretFilter docsImportSecretFilter;

    @Autowired
    McpAccessFilter mcpAccessFilter;

    @Value("${cors.allowed-pattern}")
    private String allowedOrigin;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // ASYNC dispatch (SseEmitter re-dispatch for streaming) is permitted:
                        // DispatcherType.ASYNC is set only by the container on re-dispatch, never
                        // by a client, and SecurityFilter (OncePerRequestFilter) skips async
                        // dispatch. INVARIANT: every protected endpoint must authenticate + run its
                        // ownership check on the INITIAL REQUEST dispatch (the agent stream does, via
                        // getChat(chatId, userId)) — anything relying on auth during async re-dispatch
                        // would be silently permitted here.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        .requestMatchers(
                            "/auth/login",
                            "/auth/register",
                            "/auth/google",
                            "/auth/google/mobile",
                            "/auth/apple/mobile",
                            // Federated sign-in. Single-star on purpose: it matches
                            // /auth/oidc/providers and /auth/oidc/<slug>, and does NOT
                            // match /auth/oidc/<slug>/link, which must stay authenticated
                            // because the session is the whole proof that the person
                            // adding a second door to an account is already inside it.
                            "/auth/oidc/*",
                            "/auth/oidc/*/mobile",
                            "/auth/refresh",
                            "/auth/logout",
                            "/auth/forgot-password",
                            "/auth/reset-password/**",
                            "/auth/verify-email",
                            "/auth/resend-verification",
                            // An unsubscribe link has to work for someone who cannot log
                            // in — that is what makes it an unsubscribe link rather than a
                            // settings screen. The token in the request body is the whole
                            // proof of ownership, and RateLimitFilter bounds this path per
                            // address because an unauthenticated write is otherwise
                            // unthrottled: every other branch of that filter needs a user
                            // id and lets the request through when there is none.
                            "/notification/unsubscribe",
                            // How an outside agent gets its token (OAuth 2.1). It has no
                            // session: PKCE and a fixed return address carry the proof. The
                            // consent itself is /connections/agents/authorize, which needs one.
                            "/oauth/register",
                            "/oauth/token",
                            "/oauth/revoke"
                        ).permitAll()
                        // Outside agents, over MCP. McpAccessFilter is the only thing that
                        // grants this authority, so a session's JWT opens nothing here.
                        .requestMatchers("/mcp").hasAuthority(McpAccessFilter.AUTHORITY)
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers("/docs/admin/**").authenticated()
                        .requestMatchers("/docs/**").permitAll()
                        // Outside the JWT filter on purpose: the callers are an <img src>
                        // and an <Image uri>, which cannot send a header. Authorization
                        // rides in the query string instead — UserPhotoController refuses
                        // anything without a live signature from PhotoUrlSigner.
                        .requestMatchers(HttpMethod.GET, "/user/photo/**").permitAll()
                        // The book reader's file, same reasoning: pdf.js cannot send the JWT, so
                        // the signature from BookUrlSigner rides in the query string and
                        // NotebookBookService checks it. Also in SecurityFilter's bypass. HEAD
                        // too: pdf.js may ask for the size before the first range.
                        .requestMatchers(HttpMethod.GET, "/notebook/book-files/**").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/notebook/book-files/**").permitAll()
                        // Admin console. The ADMIN role is granted only by a manual
                        // database UPDATE — no code path assigns it.
                        .requestMatchers("/feedback/admin/**").hasRole("ADMIN")
                        .anyRequest()
                        .authenticated()
                )
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp
                                .policyDirectives("default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' https: data:; connect-src 'self' https://accounts.google.com https://www.googleapis.com; font-src 'self' https: data:; frame-ancestors 'none'")
                        )
                        .referrerPolicy(referrer -> referrer
                                .policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)
                        )
                        .permissionsPolicyHeader(permissions -> permissions
                                .policy("camera=(), microphone=(), geolocation=()")
                        )
                )
                .addFilterBefore(securityFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(mcpAccessFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(docsImportSecretFilter, UsernamePasswordAuthenticationFilter.class)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()));

        return http.build();
    }

    private UrlBasedCorsConfigurationSource corsConfigurationSource(){
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        CorsConfiguration config = new CorsConfiguration();

        config.setAllowCredentials(true);
        config.addAllowedOriginPattern(allowedOrigin);
        config.addAllowedHeader("*");
        config.addExposedHeader("X-Access-Token");
        // Retry-After is not on the CORS safelist, so without this the browser cannot
        // read it even though the filter always sends it on a 429 — a web client had
        // no way to say how long the wait is. X-Rate-Limit-Remaining rides along so a
        // client can warn before it hits the wall rather than only after.
        config.addExposedHeader("Retry-After");
        config.addExposedHeader("X-Rate-Limit-Remaining");
        // The book reader: web and API are different origins, and pdf.js reads these three
        // to learn that the server answers byte ranges. Hidden, it downloads the whole book
        // before showing page 1.
        config.addExposedHeader("Accept-Ranges");
        config.addExposedHeader("Content-Range");
        config.addExposedHeader("Content-Length");
        config.addAllowedMethod("*");
        config.addAllowedMethod("GET");
        config.addAllowedMethod("POST");
        config.addAllowedMethod("PUT");
        config.addAllowedMethod("DELETE");
        // Without this no Access-Control-Max-Age is sent and browsers keep a preflight for
        // ~5 s, so about one request in three was an OPTIONS round-trip through the tunnel.
        // Chrome caps the value at 2 h; an hour keeps a CORS config change from lingering.
        config.setMaxAge(3600L);
        // Registered FIRST: the source answers with the first pattern that matches, and /**
        // matches everything. Patterns are matched against the path inside the servlet context,
        // so this is /notebook/book-files/**, not /api/v1/notebook/book-files/**.
        source.registerCorsConfiguration("/notebook/book-files/**", bookFileCors());
        for (String path : java.util.List.of("/mcp", "/oauth/register", "/oauth/token", "/oauth/revoke")) {
            source.registerCorsConfiguration(path, agentCors());
        }
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /**
     * The book reader's signed file, from any origin. On the phone the reader runs in a WebView
     * whose page origin is file:// (Android sends {@code Origin: file://}, WebKit {@code Origin:
     * null}), which the /** config above refuses with 403 "Invalid CORS request", so every book
     * opened on the phone would fail. Any origin is safe here because the signature in the URL is
     * the whole permission and no cookie or header credential is involved, hence no credentials.
     * pdf.js sends Range (and may HEAD the file first) and reads the three range headers back.
     */
    private static CorsConfiguration bookFileCors() {
        CorsConfiguration books = new CorsConfiguration();
        books.addAllowedOriginPattern("*");
        books.setAllowCredentials(false);
        books.addAllowedHeader("Range");
        books.addAllowedHeader("*");
        books.addExposedHeader("Accept-Ranges");
        books.addExposedHeader("Content-Range");
        books.addExposedHeader("Content-Length");
        books.setAllowedMethods(java.util.List.of("GET", "HEAD", "OPTIONS"));
        books.setMaxAge(3600L);
        return books;
    }

    /**
     * The routes outside agents call, from any origin: some of them run in a browser tab, and the
     * /** config above answers 403 to an origin that is not Beyou's. The MCP spec asks for an
     * Origin check against DNS rebinding, which works by borrowing what the browser sends on its
     * own. Nothing is sent on its own here: the token rides in a header the page has to hold, no
     * cookie is read, hence no credentials.
     */
    private static CorsConfiguration agentCors() {
        CorsConfiguration agents = new CorsConfiguration();
        agents.addAllowedOrigin("*");
        agents.setAllowCredentials(false);
        agents.addAllowedHeader("*");
        agents.addExposedHeader("WWW-Authenticate");
        agents.addExposedHeader("Retry-After");
        agents.setAllowedMethods(java.util.List.of("POST", "GET", "DELETE", "OPTIONS"));
        agents.setMaxAge(3600L);
        return agents;
    }

    @Bean
    public PasswordEncoder passwordEncoder(){
        return new BCryptPasswordEncoder(12);
    }
}
