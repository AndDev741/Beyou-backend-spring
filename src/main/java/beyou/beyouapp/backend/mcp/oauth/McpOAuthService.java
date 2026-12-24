package beyou.beyouapp.backend.mcp.oauth;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import lombok.extern.slf4j.Slf4j;

/**
 * The authorization server behind {@code /mcp}: OAuth 2.1 for public clients, which is what
 * Claude, ChatGPT and coding agents speak. The design is beFree's, which serves its own ledger
 * the same way.
 *
 * <p>An app registers itself, sends the person to the consent page of the web app, gets a one-time
 * code back and trades it, with its PKCE verifier, for an access token that lasts an hour and a
 * refresh token that renews it. There are no client secrets: PKCE and a fixed return address are
 * what tie a code to the app that asked for it.
 *
 * <p>Only hashes are stored. Every refresh hands out a new refresh token and retires the old one,
 * and a retired one that turns up again ends the connection.
 *
 * <p>Tokens are looked up in the database on every call instead of being signed and
 * self-contained, so disconnecting an agent takes effect on its next request.
 */
@Service
@Slf4j
public class McpOAuthService {

    /** Long enough for a browser redirect and one token call. */
    static final Duration CODE_TTL = Duration.ofMinutes(2);

    /**
     * How long a traded-in refresh token keeps working. A lost response, or two refreshes racing
     * each other, would otherwise cut a healthy connection.
     */
    static final Duration REFRESH_GRACE = Duration.ofSeconds(60);

    /** Retired refresh tokens are kept this long, so that reuse can still be told from a typo. */
    private static final Duration RETIRED_KEPT = Duration.ofDays(30);

    /** Registration is open to anyone, so rows nobody approved have a ceiling and a short life. */
    static final int MAX_UNAPPROVED_CLIENTS = 1000;
    private static final Duration UNAPPROVED_KEPT = Duration.ofDays(7);

    /** "Last used" is for the person's eyes; once a minute is plenty. */
    private static final Duration LAST_USED_STEP = Duration.ofMinutes(1);

    private static final Pattern PKCE_VALUE = Pattern.compile("[A-Za-z0-9\\-._~]{43,128}");
    private static final int MAX_REDIRECTS = 10;
    private static final int MAX_NAME_LENGTH = 80;

    private final McpClientRepository clients;
    private final McpGrantRepository grants;
    private final McpTokenRepository tokens;
    private final RedirectRules redirects;
    private final Duration accessTtl;
    private final Duration refreshTtl;
    private final SecureRandom random = new SecureRandom();

    public McpOAuthService(McpClientRepository clients, McpGrantRepository grants, McpTokenRepository tokens,
            RedirectRules redirects, @Value("${mcp.oauth.access-token-ttl:1h}") Duration accessTtl,
            @Value("${mcp.oauth.refresh-token-ttl:90d}") Duration refreshTtl) {
        this.clients = clients;
        this.grants = grants;
        this.tokens = tokens;
        this.redirects = redirects;
        this.accessTtl = accessTtl;
        this.refreshTtl = refreshTtl;
    }

    /** What an authorization request carries, under the names RFC 6749 gives them. */
    public record Authorization(String clientId, String redirectUri, String responseType, String codeChallenge,
            String codeChallengeMethod, String state) {
    }

    /** What an access token opens: whose Beyou, and how much of it. */
    public record Access(UUID grantId, UUID userId, String app, boolean write, boolean outsideApps) {
    }

    // ---- registration ----

    @Transactional
    public OAuthDto.Registered register(OAuthDto.Registration request) {
        if (request == null || request.redirectUris() == null || request.redirectUris().isEmpty()) {
            throw OAuthException.invalidRedirect("redirect_uris is required");
        }
        if (request.redirectUris().size() > MAX_REDIRECTS) {
            throw OAuthException.invalidRedirect("at most " + MAX_REDIRECTS + " redirect_uris");
        }
        for (String uri : request.redirectUris()) {
            if (!redirects.allows(uri)) {
                throw OAuthException.invalidRedirect("this server does not send codes to that redirect_uri");
            }
        }
        // A flood of registrations pushes out its own kind and never an app somebody approved.
        long over = clients.countByApprovedAtIsNull() - MAX_UNAPPROVED_CLIENTS + 1;
        if (over > 0) {
            clients.deleteAll(clients.findByApprovedAtIsNullOrderByCreatedAtAsc(Limit.of((int) over)));
        }

        McpClient client = new McpClient();
        client.setId(UUID.randomUUID());
        client.setClientId("beyou_" + secret());
        client.setName(cleanName(request.clientName()));
        client.setRedirectUris(String.join("\n", request.redirectUris()));
        client.setCreatedAt(Instant.now());
        clients.save(client);
        log.info("An agent registered to ask for access: {}", client.getName());
        return new OAuthDto.Registered(client.getClientId(), client.getName(), client.redirects(),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none",
                client.getCreatedAt().getEpochSecond());
    }

    private static String cleanName(String given) {
        String clean = given == null ? "" : given.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").strip();
        if (clean.isEmpty()) {
            return "MCP client";
        }
        return clean.length() > MAX_NAME_LENGTH ? clean.substring(0, MAX_NAME_LENGTH).strip() : clean;
    }

    // ---- consent ----

    /** Who is asking and where the answer would go, once the request is known to be sound. */
    @Transactional(readOnly = true)
    public OAuthDto.Consent consent(Authorization request, List<String> outsideApps) {
        McpClient client = check(request);
        URI to = URI.create(request.redirectUri());
        // An editor's own address (cursor://...) may carry no host a URI parser accepts.
        String host = to.getHost() == null ? to.getScheme()
                : to.getPort() < 0 ? to.getHost() : to.getHost() + ":" + to.getPort();
        return new OAuthDto.Consent(client.getName(), host, RedirectRules.loopback(request.redirectUri()) != null,
                outsideApps);
    }

    /** The person said yes. Returns where to send the browser, code attached. */
    @Transactional
    public String approve(UUID userId, Authorization request, boolean write, boolean outsideApps, String issuer) {
        McpClient client = check(request);
        Instant now = Instant.now();
        if (client.getApprovedAt() == null) {
            client.setApprovedAt(now);
        }
        McpGrant grant = new McpGrant();
        grant.setId(UUID.randomUUID());
        grant.setClient(client);
        grant.setUserId(userId);
        grant.setWriteAccess(write);
        grant.setOutsideApps(outsideApps);
        grant.setCreatedAt(now);
        grants.save(grant);
        String code = issue(grant, McpToken.Kind.CODE, CODE_TTL, request.codeChallenge(), request.redirectUri());
        log.info("User {} allowed {} into their Beyou (write: {}, outside apps: {})", userId, client.getName(), write,
                outsideApps);
        return redirect(request.redirectUri(), "code", code, request.state(), issuer);
    }

    /** The person said no. The app is told so, at the same address. */
    @Transactional(readOnly = true)
    public String deny(Authorization request, String issuer) {
        check(request);
        return redirect(request.redirectUri(), "error", "access_denied", request.state(), issuer);
    }

    /**
     * Everything that has to hold before the person is asked anything. A request that fails here is
     * shown to them as an error and goes nowhere: the return address is exactly the part that
     * cannot be trusted yet.
     */
    private McpClient check(Authorization request) {
        McpClient client = Optional.ofNullable(request.clientId()).flatMap(clients::findByClientId)
                .orElseThrow(() -> OAuthException.invalidClient("this app is not registered here"));
        String redirect = request.redirectUri();
        // The allowlist is asked again, so taking an address off it also stops apps registered before.
        if (redirect == null || !redirects.allows(redirect)
                || client.redirects().stream().noneMatch(registered -> RedirectRules.same(registered, redirect))) {
            throw OAuthException.invalidRedirect("redirect_uri is not one this app registered");
        }
        if (!"code".equals(request.responseType())) {
            throw OAuthException.invalidRequest("response_type must be code");
        }
        if (!"S256".equals(request.codeChallengeMethod())) {
            throw OAuthException.invalidRequest("code_challenge_method must be S256");
        }
        if (request.codeChallenge() == null || !PKCE_VALUE.matcher(request.codeChallenge()).matches()) {
            throw OAuthException.invalidRequest("code_challenge is required");
        }
        return client;
    }

    /** {@code iss} is RFC 9207: the app checks the answer came from the server it asked. */
    static String redirect(String uri, String key, String value, String state, String issuer) {
        StringBuilder out = new StringBuilder(uri).append(uri.contains("?") ? '&' : '?')
                .append(key).append('=').append(encode(value));
        if (state != null && !state.isEmpty()) {
            out.append("&state=").append(encode(state));
        }
        return out.append("&iss=").append(encode(issuer)).toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    // ---- tokens ----

    /**
     * Trades the one-time code for tokens. The code is spent the moment it is presented, right or
     * wrong, so a failed guess at the verifier cannot be followed by a second one. That is why a
     * refusal here does not roll back.
     */
    @Transactional(noRollbackFor = OAuthException.class)
    public OAuthDto.Tokens exchange(String code, String clientId, String redirectUri, String verifier) {
        if (blank(code) || blank(verifier)) {
            throw OAuthException.invalidRequest("code and code_verifier are required");
        }
        McpToken found = tokens.lockByHash(McpToken.Kind.CODE, hash(code))
                .orElseThrow(() -> OAuthException.invalidGrant("unknown or already used code"));
        McpGrant grant = found.getGrant();
        McpClient client = grant.getClient();
        tokens.delete(found);
        tokens.flush();

        if (!found.getExpiresAt().isAfter(Instant.now())) {
            throw OAuthException.invalidGrant("the code expired");
        }
        if (!client.getClientId().equals(clientId)) {
            throw OAuthException.invalidGrant("the code was issued to another client");
        }
        // OAuth 2.1 no longer asks for it here; when it is sent it still has to be the same one.
        if (redirectUri != null && !redirectUri.equals(found.getRedirectUri())) {
            throw OAuthException.invalidGrant("redirect_uri is not the one the code was sent to");
        }
        if (!PKCE_VALUE.matcher(verifier).matches()
                || !MessageDigest.isEqual(ascii(challenge(verifier)), ascii(found.getCodeChallenge()))) {
            throw OAuthException.invalidGrant("code_verifier does not match");
        }
        OAuthDto.Tokens issued = tokensFor(grant);
        // The same app signing in again replaces its earlier sign-in instead of piling up beside it.
        grants.deleteOthers(grant.getUserId(), client.getId(), grant.getId());
        return issued;
    }

    /**
     * Renews a connection: the refresh token presented is retired and a new one comes with the new
     * access token. A retired token that turns up after its grace means a second party holds a
     * copy, and since there is no telling which of the two is the person's app, the connection ends.
     */
    @Transactional(noRollbackFor = OAuthException.class)
    public OAuthDto.Tokens refresh(String refreshToken, String clientId) {
        if (blank(refreshToken)) {
            throw OAuthException.invalidRequest("refresh_token is required");
        }
        McpToken found = tokens.lockByHash(McpToken.Kind.REFRESH, hash(refreshToken))
                .orElseThrow(() -> OAuthException.invalidGrant("unknown refresh token"));
        McpGrant grant = found.getGrant();
        if (clientId != null && !grant.getClient().getClientId().equals(clientId)) {
            throw OAuthException.invalidGrant("the refresh token was issued to another client");
        }
        Instant now = Instant.now();
        if (!found.getExpiresAt().isAfter(now)) {
            if (found.isSuperseded()) {
                log.warn("A retired refresh token of {} was presented again; ending connection {}",
                        grant.getClient().getName(), grant.getId());
            }
            grants.deleteGrant(grant.getId());
            throw OAuthException.invalidGrant("the refresh token is no longer valid; sign in again");
        }
        if (!found.isSuperseded()) {
            found.setSuperseded(true);
            Instant graceEnds = now.plus(REFRESH_GRACE);
            if (found.getExpiresAt().isAfter(graceEnds)) {
                found.setExpiresAt(graceEnds);
            }
        }
        return tokensFor(grant);
    }

    /** RFC 7009. Handing back either token ends the whole connection; an unknown token is no error. */
    @Transactional
    public void revoke(String token) {
        if (blank(token)) {
            return;
        }
        tokens.findWithGrant(hash(token))
                .filter(found -> found.getKind() != McpToken.Kind.CODE)
                .ifPresent(found -> grants.deleteGrant(found.getGrant().getId()));
    }

    /** What an access token opens, or nothing when it is unknown or past its hour. */
    @Transactional
    public Optional<Access> authenticate(String accessToken) {
        if (blank(accessToken) || accessToken.length() > 200) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        return tokens.findWithGrant(hash(accessToken))
                .filter(found -> found.getKind() == McpToken.Kind.ACCESS && found.getExpiresAt().isAfter(now))
                .map(found -> {
                    McpGrant grant = found.getGrant();
                    Instant stale = now.minus(LAST_USED_STEP);
                    if (grant.getLastUsedAt() == null || grant.getLastUsedAt().isBefore(stale)) {
                        grants.touch(grant.getId(), now, stale);
                    }
                    return new Access(grant.getId(), grant.getUserId(), grant.getClient().getName(),
                            grant.isWriteAccess(), grant.isOutsideApps());
                });
    }

    // ---- connected agents ----

    @Transactional(readOnly = true)
    public List<OAuthDto.Agent> agents(UUID userId) {
        return grants.findLive(userId, Instant.now()).stream()
                .map(grant -> new OAuthDto.Agent(grant.getId(), grant.getClient().getName(), grant.isWriteAccess(),
                        grant.isOutsideApps(), grant.getCreatedAt(), grant.getLastUsedAt()))
                .toList();
    }

    @Transactional
    public void disconnect(UUID userId, UUID grantId) {
        if (grants.deleteOwned(grantId, userId) == 0) {
            throw new BusinessException(ErrorKey.MCP_AGENT_NOT_FOUND, "No such connected agent");
        }
        log.info("User {} disconnected agent {}", userId, grantId);
    }

    /** Every agent at once: a password reset ends them with the sessions. */
    @Transactional
    public void disconnectAll(UUID userId) {
        grants.deleteAllForUser(userId);
    }

    /** For the account export: who was let in and how far. No token leaves, hashed or not. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> exportForUser(UUID userId) {
        return agents(userId).stream().map(agent -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("app", agent.app());
            map.put("write", agent.write());
            map.put("outsideApps", agent.outsideApps());
            map.put("connectedAt", agent.connectedAt());
            map.put("lastUsedAt", agent.lastUsedAt());
            return map;
        }).toList();
    }

    /** Clears what has run out: tokens, grants no live token is left of, and apps nobody approved. */
    @Scheduled(cron = "0 23 * * * *")
    @Transactional
    public void sweep() {
        Instant now = Instant.now();
        tokens.deleteExpired(now, now.minus(RETIRED_KEPT));
        grants.deleteWithoutLiveToken(now);
        clients.deleteNeverApprovedBefore(now.minus(UNAPPROVED_KEPT));
    }

    // ---- internals ----

    private OAuthDto.Tokens tokensFor(McpGrant grant) {
        String access = issue(grant, McpToken.Kind.ACCESS, accessTtl, null, null);
        String refresh = issue(grant, McpToken.Kind.REFRESH, refreshTtl, null, null);
        String scope = "read" + (grant.isWriteAccess() ? " write" : "") + (grant.isOutsideApps() ? " outside_apps" : "");
        return new OAuthDto.Tokens(access, "Bearer", accessTtl.toSeconds(), refresh, scope);
    }

    private String issue(McpGrant grant, McpToken.Kind kind, Duration ttl, String challenge, String redirectUri) {
        String value = switch (kind) {
            case CODE -> "byc_";
            case ACCESS -> "bya_";
            case REFRESH -> "byr_";
        } + secret();
        McpToken token = new McpToken();
        token.setId(UUID.randomUUID());
        token.setGrant(grant);
        token.setKind(kind);
        token.setTokenHash(hash(value));
        token.setExpiresAt(Instant.now().plus(ttl));
        token.setCodeChallenge(challenge);
        token.setRedirectUri(redirectUri);
        tokens.save(token);
        return value;
    }

    /** 256 random bits, URL-safe. */
    private String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String value) {
        return HexFormat.of().formatHex(sha256(value));
    }

    /** PKCE S256: the challenge an app sends first is the hash of the verifier it sends last. */
    static String challenge(String verifier) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
