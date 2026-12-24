package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A secret handed to an app: the one-time code, an access token or a refresh token. Only its
 * SHA-256 is stored. The secrets are 256 random bits, so a plain hash is enough and finding one
 * is a single indexed read.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "mcp_tokens")
public class McpToken {

    /** Mirrored by the CHECK on {@code mcp_tokens.kind} (V56). */
    public enum Kind {
        CODE, ACCESS, REFRESH
    }

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    @JoinColumn(name = "grant_id", nullable = false, updatable = false)
    private McpGrant grant;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 8)
    private Kind kind;

    @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** A refresh token that was already traded for a newer one. */
    @Column(nullable = false)
    private boolean superseded;

    /** Codes only: the PKCE challenge the app has to answer. */
    @Column(name = "code_challenge", updatable = false, length = 128)
    private String codeChallenge;

    /** Codes only: where the code was sent, which the app has to repeat. */
    @Column(name = "redirect_uri", updatable = false, columnDefinition = "text")
    private String redirectUri;
}
