package beyou.beyouapp.backend.domain.connections.befree;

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
 * One account's connection to beFree, and the trip that makes it (V51).
 *
 * <p>The row exists from the first time the person leaves for beFree's consent screen. It is a
 * connection once {@link #refreshTokenEnc} is set. The {@code pending} fields hold a trip that
 * is not finished and are cleared the moment it is, so a trip given up half way leaves a
 * working connection as it was.
 *
 * <p>{@link #refreshTokenEnc} and {@link #pendingVerifierEnc} are written by {@link TokenCipher}.
 * {@link #userId} is the key and a bare id; the foreign key and its cascade live in V51.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(name = "befree_connections")
public class BefreeConnection {

    @Id
    @Column(name = "user_id", updatable = false, nullable = false)
    private UUID userId;

    /** The client this server registered at beFree for the trip that made the connection. */
    @Column(name = "client_id", length = 160)
    private String clientId;

    /** What the person chose here. Never read above what they allowed at beFree. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private ConnectionLevel level;

    /** Whether the person let this connection change the ledger, on beFree's own screen. */
    @Column(name = "write_granted", nullable = false)
    private boolean writeGranted;

    @Column(name = "refresh_token_enc", columnDefinition = "text")
    @ToString.Exclude
    private String refreshTokenEnc;

    /** beFree refused the stored grant. Nothing is read until the person connects again. */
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

    /** The highest level the grant at beFree covers. */
    public ConnectionLevel ceiling() {
        if (!isConnected()) {
            return ConnectionLevel.OFF;
        }
        return writeGranted ? ConnectionLevel.ACT : ConnectionLevel.READ;
    }
}
