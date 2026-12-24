package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * The switch for the assistant's own pass and what the pass remembers between runs, one row
 * per account. No row reads as off. The primary key is the user id; its foreign key and
 * cascade live in V50.
 *
 * <p>{@link #mailSeenUntil} is the only thing kept about a person's mailbox: a moment in time.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(name = "agent_proactive")
public class AgentProactive {

    @Id
    @Column(name = "user_id", updatable = false, nullable = false)
    private UUID userId;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "last_run_at")
    private Instant lastRunAt;

    /** The day, on the account's calendar, of the last scheduled pass. */
    @Column(name = "last_run_day")
    private LocalDate lastRunDay;

    @Column(name = "mail_seen_until")
    private Instant mailSeenUntil;

    /** The conversation the pass writes into. No foreign key: see V50. */
    @Column(name = "updates_chat_id")
    private UUID updatesChatId;

    /** The pass wrote something the person has not opened yet. */
    @Column(nullable = false)
    private boolean unread;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
