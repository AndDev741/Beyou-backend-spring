package beyou.beyouapp.backend.domain.connections;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import beyou.beyouapp.backend.domain.connections.dto.ConnectionsDTO;
import beyou.beyouapp.backend.domain.connections.google.GoogleApi;
import beyou.beyouapp.backend.domain.connections.google.GoogleApiException;
import beyou.beyouapp.backend.domain.connections.google.GoogleScopes;
import beyou.beyouapp.backend.domain.connections.pass.AgentProactiveRepository;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.user.User;
import lombok.extern.slf4j.Slf4j;

/**
 * A person's Google account, connected to their Beyou account: the trip to the consent screen
 * and back, the level they chose for each app, the tokens, and the way out.
 *
 * <p><b>The trip.</b> {@link #start} writes a {@link ConnectionTicket} and sends the person to
 * Google with a random value as OAuth state. Google returns to the web address the sign-in flow
 * already uses, and the client posts the code and the state to {@link #complete}, which only
 * goes on when the ticket for that state belongs to whoever is signed in. That check is what
 * stops a crafted return address from tying an attacker's Google account to a victim's Beyou
 * account.
 *
 * <p><b>The levels.</b> What Google granted is a ceiling and what the person chose sits under
 * it. Lowering a level needs nothing from Google; raising it past the ceiling is refused with
 * {@code CONNECTION_CONSENT_NEEDED} and the client starts another trip.
 *
 * <p><b>The tokens.</b> The refresh token is stored encrypted ({@link TokenCipher}). Access
 * tokens live an hour and are kept in memory only, per instance. When Google refuses the
 * refresh token the account is marked {@code needsReconnect} and every read stops until the
 * person connects again.
 *
 * <p>Nothing here is {@code @Transactional} and nothing may be: every method that reaches
 * Google would hold a database connection for as long as Google took to answer. Each
 * repository call is its own short transaction.
 */
@Service
@Slf4j
public class GoogleConnectionService {

    /** How long a person has to finish Google's consent screen. */
    public static final Duration TICKET_TTL = Duration.ofMinutes(15);
    /** An access token this close to its end is replaced before it is used. */
    private static final Duration TOKEN_MARGIN = Duration.ofSeconds(60);

    /**
     * Where "Connected apps" is, in words the model passes on. The assistant has no page: it
     * opens over every page on the web and as a sheet on the phone, and both show the block
     * from the top of the chat. The Second Brain page carries the same block on both clients,
     * which makes it the one address that can be linked.
     */
    public static final String CONNECTED_APPS_PLACE =
            "which opens from the top of the assistant and also sits on the Second Brain page (/second-brain)";

    private final GoogleApi google;
    private final ConnectedAccountRepository accounts;
    private final ConnectionTicketRepository tickets;
    private final AgentProactiveRepository proactive;
    private final TokenCipher cipher;
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentMap<UUID, CachedToken> accessTokens = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    private record CachedToken(String token, Instant expiresAt) {}

    public GoogleConnectionService(GoogleApi google, ConnectedAccountRepository accounts,
            ConnectionTicketRepository tickets, AgentProactiveRepository proactive, TokenCipher cipher) {
        this.google = google;
        this.accounts = accounts;
        this.tickets = tickets;
        this.proactive = proactive;
        this.cipher = cipher;
    }

    // ---- what the page shows ----

    public ConnectionsDTO get(UUID userId) {
        return toDto(accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE).orElse(null));
    }

    private ConnectionsDTO toDto(ConnectedAccount account) {
        List<ConnectionsDTO.Source> sources = new ArrayList<>();
        Set<String> scopes = account == null ? Set.of() : GoogleScopes.parse(account.getGrantedScopes());
        for (GoogleSource source : GoogleSource.values()) {
            ConnectionLevel ceiling = account == null ? ConnectionLevel.OFF : GoogleScopes.granted(source, scopes);
            ConnectionLevel level = account == null ? ConnectionLevel.OFF : account.level(source).cap(ceiling);
            sources.add(new ConnectionsDTO.Source(source, level, levelsUpTo(ceiling)));
        }
        return new ConnectionsDTO(google.available(), new ConnectionsDTO.Google(
                account != null,
                account == null ? null : account.getAccountEmail(),
                account != null && account.isNeedsReconnect(),
                sources));
    }

    private static List<ConnectionLevel> levelsUpTo(ConnectionLevel ceiling) {
        return switch (ceiling) {
            case OFF -> List.of();
            case READ -> List.of(ConnectionLevel.READ);
            case ACT -> List.of(ConnectionLevel.READ, ConnectionLevel.ACT);
        };
    }

    // ---- the trip to Google and back ----

    /**
     * @return the address of Google's consent screen
     * @throws BusinessException {@code CONNECTION_UNAVAILABLE} when the server has no Google
     *                           client, {@code INVALID_REQUEST} when both levels are OFF
     */
    public String start(User user, ConnectionLevel calendar, ConnectionLevel gmail, ConnectionClient client) {
        if (!google.available()) {
            throw new BusinessException(ErrorKey.CONNECTION_UNAVAILABLE, "Connecting Google is not available on this server");
        }
        if (calendar == ConnectionLevel.OFF && gmail == ConnectionLevel.OFF) {
            throw new BusinessException(ErrorKey.INVALID_REQUEST, "Ask for at least one of Google Calendar and Gmail");
        }
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String state = client.statePrefix() + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);

        Instant now = clock.instant();
        ConnectionTicket ticket = new ConnectionTicket();
        ticket.setId(UUID.randomUUID());
        ticket.setUserId(user.getId());
        ticket.setTicketHash(sha256(state));
        ticket.setClient(client);
        ticket.setCalendarLevel(calendar);
        ticket.setGmailLevel(gmail);
        ticket.setCreatedAt(now);
        ticket.setExpiresAt(now.plus(TICKET_TTL));
        tickets.deleteAllOfUser(user.getId());
        tickets.save(ticket);

        Optional<ConnectedAccount> existing = accounts.findByUserIdAndProvider(user.getId(), ConnectionProvider.GOOGLE);
        // The account already connected, or the one they sign in to Beyou with. Only a hint:
        // Google still lets them pick another.
        String hint = existing.map(ConnectedAccount::getAccountEmail)
                .orElse(user.isGoogleAccount() ? user.getEmail() : null);
        return google.authUrl(state, GoogleScopes.toRequest(calendar, gmail), hint);
    }

    /**
     * @throws BusinessException {@code CONNECTION_TICKET_INVALID} when the state is not a ticket
     *                           of this person's or has expired, {@code CONNECTION_OAUTH_FAILED}
     *                           when Google refused the code or granted neither app
     */
    public ConnectionsDTO complete(User user, String code, String state) {
        if (!google.available()) {
            throw new BusinessException(ErrorKey.CONNECTION_UNAVAILABLE, "Connecting Google is not available on this server");
        }
        ConnectionTicket ticket = tickets.findByTicketHash(sha256(state)).orElse(null);
        if (ticket == null || !ticket.getUserId().equals(user.getId())
                || ticket.getExpiresAt().isBefore(clock.instant())
                // The delete is the claim: of two requests carrying one state, one goes on.
                || tickets.consume(ticket.getId()) == 0) {
            throw new BusinessException(ErrorKey.CONNECTION_TICKET_INVALID,
                    "This Google connection was not started from this account, or it took too long");
        }

        GoogleApi.Grant grant;
        try {
            grant = google.exchangeCode(code);
        } catch (GoogleApiException e) {
            log.warn("Google refused the connection code for user {}: {}", user.getId(), e.kind());
            throw new BusinessException(ErrorKey.CONNECTION_OAUTH_FAILED, "Google did not complete the connection");
        }

        ConnectionLevel calendarCeiling = GoogleScopes.granted(GoogleSource.GOOGLE_CALENDAR, grant.scopes());
        ConnectionLevel gmailCeiling = GoogleScopes.granted(GoogleSource.GMAIL, grant.scopes());
        if (calendarCeiling == ConnectionLevel.OFF && gmailCeiling == ConnectionLevel.OFF) {
            // The person left every box unticked on Google's screen. There is nothing to keep.
            google.revoke(grant.refreshToken());
            throw new BusinessException(ErrorKey.CONNECTION_OAUTH_FAILED,
                    "Google granted access to neither Google Calendar nor Gmail");
        }

        Instant now = clock.instant();
        ConnectedAccount account = accounts.findByUserIdAndProvider(user.getId(), ConnectionProvider.GOOGLE).orElse(null);
        if (account != null && account.getAccountEmail() != null && grant.email() != null
                && !account.getAccountEmail().equalsIgnoreCase(grant.email())) {
            // Another Google account takes the place of the one before, whose grant ends here.
            // Never done for the same account: revoking any of an account's tokens ends the
            // whole grant, the new token included.
            revokeQuietly(account);
        }
        if (account == null) {
            account = new ConnectedAccount();
            account.setId(UUID.randomUUID());
            account.setUserId(user.getId());
            account.setProvider(ConnectionProvider.GOOGLE);
            account.setCreatedAt(now);
        }
        account.setAccountEmail(grant.email());
        account.setRefreshTokenEnc(cipher.encrypt(grant.refreshToken()));
        account.setGrantedScopes(String.join(" ", grant.scopes()));
        // What they asked for, under what Google gave. A box left unticked lowers that app.
        account.setCalendarLevel(ticket.getCalendarLevel().cap(calendarCeiling));
        account.setGmailLevel(ticket.getGmailLevel().cap(gmailCeiling));
        account.setNeedsReconnect(false);
        account.setUpdatedAt(now);
        account = accounts.save(account);
        accessTokens.put(user.getId(),
                new CachedToken(grant.accessToken(), now.plusSeconds(grant.expiresInSeconds())));
        log.info("User {} connected a Google account (calendar {}, gmail {})", user.getId(),
                account.getCalendarLevel(), account.getGmailLevel());
        return toDto(account);
    }

    // ---- levels ----

    /**
     * @throws BusinessException {@code CONNECTION_NOT_CONNECTED} with no account,
     *                           {@code CONNECTION_CONSENT_NEEDED} when the level is above what
     *                           Google granted or the grant has to be renewed first
     */
    public ConnectionsDTO setLevel(UUID userId, GoogleSource source, ConnectionLevel level) {
        ConnectedAccount account = accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE)
                .orElseThrow(() -> new BusinessException(ErrorKey.CONNECTION_NOT_CONNECTED, "No Google account is connected"));
        ConnectionLevel ceiling = GoogleScopes.granted(source, GoogleScopes.parse(account.getGrantedScopes()));
        if (level != ConnectionLevel.OFF && (!ceiling.atLeast(level) || account.isNeedsReconnect())) {
            throw new BusinessException(ErrorKey.CONNECTION_CONSENT_NEEDED,
                    "Google has not granted this access yet");
        }
        account.setLevel(source, level);
        account.setUpdatedAt(clock.instant());
        return toDto(accounts.save(account));
    }

    /** The level in effect for one app: OFF with no account or a refused grant. */
    public ConnectionLevel level(UUID userId, GoogleSource source) {
        ConnectedAccount account = accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE).orElse(null);
        return effectiveLevel(account, source);
    }

    private static ConnectionLevel effectiveLevel(ConnectedAccount account, GoogleSource source) {
        if (account == null || account.isNeedsReconnect()) {
            return ConnectionLevel.OFF;
        }
        return account.level(source)
                .cap(GoogleScopes.granted(source, GoogleScopes.parse(account.getGrantedScopes())));
    }

    /** Whether the assistant can read anything outside Beyou for this account. */
    public boolean readsAnything(UUID userId) {
        ConnectedAccount account = accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE).orElse(null);
        return effectiveLevel(account, GoogleSource.GOOGLE_CALENDAR).atLeast(ConnectionLevel.READ)
                || effectiveLevel(account, GoogleSource.GMAIL).atLeast(ConnectionLevel.READ);
    }

    /**
     * Two or three lines for the assistant's system prompt: what is connected and how far it
     * may go, so it neither offers what it cannot do nor asks for what it already has.
     */
    public String describeForPrompt(UUID userId) {
        if (!google.available()) {
            return "Outside apps cannot be connected on this server. Do not offer to read mail or Google Calendar.";
        }
        ConnectedAccount account = accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE).orElse(null);
        if (account == null) {
            return "No outside app is connected. The person can connect Google Calendar and Gmail under "
                    + "\"Connected apps\", " + CONNECTED_APPS_PLACE + ". Until then the Google and Gmail "
                    + "tools answer that nothing is connected.";
        }
        if (account.isNeedsReconnect()) {
            return "A Google account was connected but Google no longer accepts the stored access. The person "
                    + "has to connect again under \"Connected apps\", " + CONNECTED_APPS_PLACE + ".";
        }
        return "A Google account is connected. Google Calendar: "
                + describe(effectiveLevel(account, GoogleSource.GOOGLE_CALENDAR), "read events",
                        "read events and queue new ones for the person's approval")
                + ". Gmail: "
                + describe(effectiveLevel(account, GoogleSource.GMAIL), "search and read mail",
                        "search and read mail and queue emails for the person's approval")
                + ". The person changes these under \"Connected apps\", " + CONNECTED_APPS_PLACE + ".";
    }

    private static String describe(ConnectionLevel level, String read, String act) {
        return switch (level) {
            case OFF -> "off (you may not touch it)";
            case READ -> "read only (you may " + read + ")";
            case ACT -> "read and act (you may " + act + ")";
        };
    }

    // ---- calling Google for an account ----

    /**
     * Runs one call against Google with a valid access token for this person.
     *
     * @param needed the level the call needs in that app
     * @throws BusinessException {@code CONNECTION_NOT_CONNECTED}, {@code CONNECTION_CONSENT_NEEDED},
     *                           {@code GOOGLE_API_DISABLED}, {@code GOOGLE_ITEM_NOT_FOUND} or
     *                           {@code GOOGLE_REQUEST_FAILED}
     */
    public <T> T withGoogle(UUID userId, GoogleSource source, ConnectionLevel needed, Function<String, T> call) {
        ConnectedAccount account = accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE).orElse(null);
        if (account == null || account.isNeedsReconnect()) {
            throw new BusinessException(ErrorKey.CONNECTION_NOT_CONNECTED, "No Google account is connected");
        }
        if (!effectiveLevel(account, source).atLeast(needed)) {
            throw new BusinessException(ErrorKey.CONNECTION_CONSENT_NEEDED,
                    "The person has not allowed this in " + (source == GoogleSource.GMAIL ? "Gmail" : "Google Calendar"));
        }
        try {
            return call.apply(accessToken(account, false));
        } catch (GoogleApiException first) {
            if (first.kind() != GoogleApiException.Kind.GRANT_REVOKED) {
                throw translate(first);
            }
            // A 401 on a token this instance thought was good: it may only have been cut short
            // at Google. One fresh token, one more try, and then the grant is taken as gone.
            try {
                return call.apply(accessToken(account, true));
            } catch (GoogleApiException second) {
                if (second.kind() == GoogleApiException.Kind.GRANT_REVOKED) {
                    markNeedsReconnect(account);
                    throw new BusinessException(ErrorKey.CONNECTION_NOT_CONNECTED, "Google no longer accepts the stored access");
                }
                throw translate(second);
            }
        }
    }

    private static BusinessException translate(GoogleApiException e) {
        return switch (e.kind()) {
            case INSUFFICIENT_SCOPE -> new BusinessException(ErrorKey.CONNECTION_CONSENT_NEEDED, e.getMessage());
            case API_DISABLED -> new BusinessException(ErrorKey.GOOGLE_API_DISABLED, e.getMessage());
            case NOT_FOUND -> new BusinessException(ErrorKey.GOOGLE_ITEM_NOT_FOUND, e.getMessage());
            default -> new BusinessException(ErrorKey.GOOGLE_REQUEST_FAILED, e.getMessage());
        };
    }

    private String accessToken(ConnectedAccount account, boolean forceFresh) {
        Instant now = clock.instant();
        CachedToken cached = accessTokens.get(account.getUserId());
        if (!forceFresh && cached != null && cached.expiresAt().isAfter(now.plus(TOKEN_MARGIN))) {
            return cached.token();
        }
        String refreshToken;
        try {
            refreshToken = cipher.decrypt(account.getRefreshTokenEnc());
        } catch (IllegalStateException e) {
            log.error("The stored Google token of user {} cannot be read (was the key changed?)", account.getUserId());
            markNeedsReconnect(account);
            throw new BusinessException(ErrorKey.CONNECTION_NOT_CONNECTED, "The stored Google access cannot be read");
        }
        try {
            GoogleApi.AccessToken fresh = google.refresh(refreshToken);
            accessTokens.put(account.getUserId(),
                    new CachedToken(fresh.token(), now.plusSeconds(fresh.expiresInSeconds())));
            return fresh.token();
        } catch (GoogleApiException e) {
            if (e.kind() == GoogleApiException.Kind.GRANT_REVOKED) {
                markNeedsReconnect(account);
                throw new BusinessException(ErrorKey.CONNECTION_NOT_CONNECTED, "Google no longer accepts the stored access");
            }
            throw translate(e);
        }
    }

    private void markNeedsReconnect(ConnectedAccount account) {
        accessTokens.remove(account.getUserId());
        account.setNeedsReconnect(true);
        account.setUpdatedAt(clock.instant());
        accounts.save(account);
        log.warn("Google refused the stored grant of user {}: marked for reconnecting", account.getUserId());
    }

    // ---- the way out ----

    /** Ends the grant at Google and deletes what Beyou stored. The pass is switched off with it. */
    public ConnectionsDTO disconnect(UUID userId) {
        ConnectedAccount account = accounts.findByUserIdAndProvider(userId, ConnectionProvider.GOOGLE).orElse(null);
        if (account != null) {
            revokeQuietly(account);
            accounts.delete(account);
            accessTokens.remove(userId);
            proactive.switchOff(userId, clock.instant());
            log.info("User {} disconnected their Google account", userId);
        }
        return toDto(null);
    }

    /**
     * For account deletion: reads the token now, because the row cascades away with the
     * account, and calls Google once the deletion has committed. The shape of
     * {@code AppleTokenRevocation.revokeAfterCommit}, for the same reason.
     */
    public void revokeAfterCommit(User user) {
        ConnectedAccount account = accounts.findByUserIdAndProvider(user.getId(), ConnectionProvider.GOOGLE).orElse(null);
        if (account == null) {
            return;
        }
        String refreshToken;
        try {
            refreshToken = cipher.decrypt(account.getRefreshTokenEnc());
        } catch (IllegalStateException e) {
            log.warn("The Google grant of deleted account {} is not revoked: its token cannot be read", user.getId());
            return;
        }
        UUID userId = user.getId();
        Runnable revoke = () -> {
            accessTokens.remove(userId);
            if (google.revoke(refreshToken)) {
                log.info("Revoked the Google grant of deleted account {}", userId);
            } else {
                log.error("Google did not confirm the revocation for deleted account {}; the grant stays "
                        + "until the person removes it in their Google account", userId);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    revoke.run();
                }
            });
        } else {
            revoke.run();
        }
    }

    private void revokeQuietly(ConnectedAccount account) {
        try {
            if (!google.revoke(cipher.decrypt(account.getRefreshTokenEnc()))) {
                log.warn("Google did not confirm the revocation for user {}", account.getUserId());
            }
        } catch (IllegalStateException e) {
            log.warn("The Google grant of user {} is not revoked: its token cannot be read", account.getUserId());
        }
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Test seam. */
    void setClock(Clock clock) {
        this.clock = clock;
    }
}
