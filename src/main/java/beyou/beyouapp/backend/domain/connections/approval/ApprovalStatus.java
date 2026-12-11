package beyou.beyouapp.backend.domain.connections.approval;

/** Mirrored by the CHECK on {@code agent_approvals.status} (V50). */
public enum ApprovalStatus {
    PENDING,
    /** Approved and carried out. */
    DONE,
    REJECTED,
    /** Nobody answered before its moment passed. */
    EXPIRED,
    /** Approved, and the action did not go through. */
    FAILED
}
