package beyou.beyouapp.backend.domain.connections;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * One outside account a person connected: which one, what the provider granted, and how far
 * they let the assistant go.
 *
 * <p>{@link #refreshTokenEnc} is the provider's refresh token as {@link TokenCipher} wrote it.
 * The plain token exists only in memory, for as long as one call to the provider takes.
 * {@link #userId} is a bare id; the foreign key and its cascade live in V50.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(
    name = "connected_accounts",
    uniqueConstraints = @UniqueConstraint(
            name = "connected_accounts_user_provider_key", columnNames = {"user_id", "provider"})
)
public class ConnectedAccount {

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private ConnectionProvider provider;

    @Column(name = "account_email", length = 320)
    private String accountEmail;

    @Column(name = "refresh_token_enc", nullable = false, columnDefinition = "text")
    @ToString.Exclude
    private String refreshTokenEnc;

    /** What the provider granted, space separated, as its token answer lists it. */
    @Column(name = "granted_scopes", nullable = false, columnDefinition = "text")
    private String grantedScopes;

    @Enumerated(EnumType.STRING)
    @Column(name = "calendar_level", nullable = false, length = 8)
    private ConnectionLevel calendarLevel;

    @Enumerated(EnumType.STRING)
    @Column(name = "gmail_level", nullable = false, length = 8)
    private ConnectionLevel gmailLevel;

    /** The provider refused the stored grant. Nothing is read until the person connects again. */
    @Column(name = "needs_reconnect", nullable = false)
    private boolean needsReconnect;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public ConnectionLevel level(GoogleSource source) {
        return source == GoogleSource.GOOGLE_CALENDAR ? calendarLevel : gmailLevel;
    }

    public void setLevel(GoogleSource source, ConnectionLevel level) {
        if (source == GoogleSource.GOOGLE_CALENDAR) {
            this.calendarLevel = level;
        } else {
            this.gmailLevel = level;
        }
    }
}
