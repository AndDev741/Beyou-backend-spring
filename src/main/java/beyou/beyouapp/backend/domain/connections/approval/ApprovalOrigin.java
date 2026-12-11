package beyou.beyouapp.backend.domain.connections.approval;

/** Where a proposal came from. Mirrored by the CHECK on {@code agent_approvals.origin} (V50). */
public enum ApprovalOrigin {
    /** A conversation the person was having. */
    CHAT,
    /** The assistant's own pass, with nobody at the keyboard. */
    PASS
}
