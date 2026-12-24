package beyou.beyouapp.backend.domain.connections;

import java.time.Instant;
import java.util.UUID;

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
 * Proof that a return from Google's consent screen belongs to the person who left for it.
 *
 * <p>The value Google carries as OAuth {@code state} is random and is never stored: only its
 * SHA-256 is. The ticket remembers who asked and for which levels, lives
 * {@link GoogleConnectionService#TICKET_TTL} and is deleted when it is used. Without it, a
 * signed-in person tricked into opening a crafted return address would connect somebody
 * else's Google account to their Beyou account.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(name = "connection_tickets")
public class ConnectionTicket {

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "ticket_hash", nullable = false, updatable = false, length = 64)
    @ToString.Exclude
    private String ticketHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 8)
    private ConnectionClient client;

    @Enumerated(EnumType.STRING)
    @Column(name = "calendar_level", nullable = false, updatable = false, length = 8)
    private ConnectionLevel calendarLevel;

    @Enumerated(EnumType.STRING)
    @Column(name = "gmail_level", nullable = false, updatable = false, length = 8)
    private ConnectionLevel gmailLevel;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
