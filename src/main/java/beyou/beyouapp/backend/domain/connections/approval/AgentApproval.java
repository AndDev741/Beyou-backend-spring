package beyou.beyouapp.backend.domain.connections.approval;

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
 * One thing the assistant wants to do outside its own notes, waiting for the person's answer.
 *
 * <p>Nothing that leaves Beyou happens from a tool call. The tool writes a row here and
 * returns at once, the assistant carries on, and the action runs when the person approves it,
 * from {@link ApprovalService#approve}. {@link #userId} is a bare id; the foreign key and its
 * cascade live in V50.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(name = "agent_approvals")
public class AgentApproval {

    /** Mirrors the varchar(255) in V50. */
    public static final int TITLE_MAX = 255;
    /** Mirrors the varchar(500) in V50. */
    public static final int REASON_MAX = 500;
    /** Proposals that may wait for an answer at once. Past it the assistant is told to stop. */
    public static final int MAX_PENDING = 20;

    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 30)
    private ApprovalKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private ApprovalStatus status;

    @Column(nullable = false, updatable = false, length = TITLE_MAX)
    private String title;

    /**
     * JSON whose shape follows {@link #kind}: {@link ApprovalDTO} lists the fields of each. The
     * comment on this column in V50 names an {@code ApprovalDetail} class, which never existed.
     */
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    @ToString.Exclude
    private String detail;

    @Column(updatable = false, length = REASON_MAX)
    @ToString.Exclude
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 8)
    private ApprovalOrigin origin;

    /** The conversation it was proposed in. No foreign key: see V50. */
    @Column(name = "chat_id", updatable = false)
    private UUID chatId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    /**
     * When the person answered. Set by the claim that comes before the outside call, while the
     * status is still PENDING, which is what makes a second tap on Approve find nothing to do.
     */
    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "error_key", length = 60)
    private String errorKey;

    @Column(length = 1000)
    private String link;

    /**
     * When a phone notification that counted this proposal went out (V53). Null until then,
     * which is what the reminder looks for, so one proposal causes at most one notification.
     */
    @Column(name = "push_sent_at")
    private Instant pushSentAt;
}
