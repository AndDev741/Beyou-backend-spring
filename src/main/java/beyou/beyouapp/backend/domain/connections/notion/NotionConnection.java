package beyou.beyouapp.backend.domain.connections.notion;

import java.time.Instant;
import java.util.UUID;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.TokenCipher;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * One account's connection to Notion, and the trip that makes it (V52).
 *
 * <p>The row exists from the first time the person leaves for Notion's consent screen. It is a
 * connection once {@link #refreshTokenEnc} is set. The {@code pending} fields hold a trip that
 * is not finished and are cleared the moment it is, so a trip given up half way leaves a
 * working connection as it was.
 *
 * <p>{@link #refreshTokenEnc} and {@link #pendingVerifierEnc} are written by {@link TokenCipher}.
 * {@link #userId} is the key and a bare id; the foreign key and its cascade live in V52.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(name = "notion_connections")
public class NotionConnection {

    public static final int WORKSPACE_MAX = 200;

    @Id
    @Column(name = "user_id", updatable = false, nullable = false)
    private UUID userId;

    /** The client this server registered at Notion for the trip that made the connection. */
    @Column(name = "client_id", length = 160)
    private String clientId;

    /** What the person chose here. Never read above what they allowed at Notion. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private ConnectionLevel level;

    /**
     * Whether the grant lets this connection change things in Notion. Notion's grant has no
     * read-only form, so this is true for every connection made so far; the column is kept so
     * the level rules read the same as the other apps'.
     */
    @Column(name = "write_granted", nullable = false)
    private boolean writeGranted;

    /** The name of the workspace the person picked on Notion's screen, as Notion gave it. May be null. */
    @Column(name = "workspace_name", length = WORKSPACE_MAX)
    private String workspaceName;

    @Column(name = "refresh_token_enc", columnDefinition = "text")
    @ToString.Exclude
    private String refreshTokenEnc;

    /** Notion refused the stored grant. Nothing is read until the person connects again. */
    @Column(name = "needs_reconnect", nullable = false)
    private boolean needsReconnect;

    @Column(name = "pending_client_id", length = 160)
    private String pendingClientId;

    @Column(name = "pending_state_hash", length = 64)
    private String pendingStateHash;

    @Column(name = "pending_verifier_enc", columnDefinition = "text")
    @ToString.Exclude
    private String pendingVerifierEnc;

    @Enumerated(EnumType.STRING)
    @Column(name = "pending_level", length = 8)
    private ConnectionLevel pendingLevel;

    @Column(name = "pending_expires_at")
    private Instant pendingExpiresAt;

    @Column(name = "connected_at")
    private Instant connectedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean isConnected() {
        return refreshTokenEnc != null;
    }

    /** The level in effect: OFF without a working grant, and never ACT without the right to write. */
    public ConnectionLevel effectiveLevel() {
        if (!isConnected() || needsReconnect) {
            return ConnectionLevel.OFF;
        }
        return level.cap(ceiling());
    }

    /** The highest level the grant at Notion covers. */
    public ConnectionLevel ceiling() {
        if (!isConnected()) {
            return ConnectionLevel.OFF;
        }
        return writeGranted ? ConnectionLevel.ACT : ConnectionLevel.READ;
    }
}
