package beyou.beyouapp.backend.domain.connections.approval;

/** What a proposal would do once approved. Mirrored by the CHECK on {@code agent_approvals.kind} (V50). */
public enum ApprovalKind {
    /** A new event on the person's primary Google calendar. */
    GOOGLE_CALENDAR_EVENT,
    /** One email sent from the person's Gmail address. */
    GMAIL_SEND,
    /** A task on Beyou's own calendar. Only the assistant's unattended pass proposes these. */
    CALENDAR_TASK
}
