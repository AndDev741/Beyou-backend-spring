package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One person's yes to one app: the row behind "connected agents". Its tokens come and go every
 * hour; the grant stays until the person disconnects the app or the app stops coming back.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "mcp_grants")
public class McpGrant {

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false, updatable = false)
    private McpClient client;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /** False when the person allowed looking only. */
    @Column(name = "write_access", nullable = false, updatable = false)
    private boolean writeAccess;

    /** Whether the app also reaches the apps the person connected to Beyou. */
    @Column(name = "outside_apps", nullable = false, updatable = false)
    private boolean outsideApps;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;
}
