package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * An app that registered itself to ask for access (RFC 7591). Registering proves nothing and
 * grants nothing: the row only fixes where a code may be sent, so that a person's yes can never
 * be redirected somewhere else.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "mcp_clients")
public class McpClient {

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "client_id", nullable = false, updatable = false, length = 80)
    private String clientId;

    /** What the app calls itself. Shown to the person, never trusted. */
    @Column(nullable = false, updatable = false, length = 80)
    private String name;

    /** One per line. */
    @Column(name = "redirect_uris", nullable = false, updatable = false, columnDefinition = "text")
    private String redirectUris;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** The first yes anybody gave it. Null rows are swept after a while, the others are kept. */
    @Column(name = "approved_at")
    private Instant approvedAt;

    public List<String> redirects() {
        return redirectUris.lines().toList();
    }
}
