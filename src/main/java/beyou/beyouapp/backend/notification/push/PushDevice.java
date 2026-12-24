package beyou.beyouapp.backend.notification.push;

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
 * One phone that asked for the assistant's notifications (table {@code push_devices}, V53).
 *
 * <p>The row is the switch: a phone that turns the notifications off deletes its row, and so
 * does Firebase telling the server the token stopped being valid. {@link #userId} is a bare
 * id; the foreign key and its cascade live in the migration.
 */
@Entity
@Table(name = "push_devices")
@Getter
@Setter
@NoArgsConstructor
@ToString
public class PushDevice {

    /** How many phones one account keeps. The one seen longest ago goes when a sixth arrives. */
    public static final int MAX_PER_ACCOUNT = 5;

    /** Firebase documents no limit for a registration token. Real ones stay under 300. */
    public static final int TOKEN_MAX = 4096;

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    /** Sends to this phone, so it is never logged, exported or answered to a client. */
    @Column(nullable = false, columnDefinition = "text")
    @ToString.Exclude
    private String token;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private PushPlatform platform;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;
}
