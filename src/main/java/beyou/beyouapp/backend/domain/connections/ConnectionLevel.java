package beyou.beyouapp.backend.domain.connections;

/**
 * How far the assistant may go in one outside app. The order is the meaning: each level
 * includes the ones before it.
 *
 * <p>Mirrored by the CHECK constraints on {@code connected_accounts} and
 * {@code connection_tickets} (V50). Adding a value here without adding it there makes every
 * write of the new level fail.
 */
public enum ConnectionLevel {
    /** The assistant does not touch the app. */
    OFF,
    /** It reads. */
    READ,
    /** It reads, and it may propose actions that wait for the person's yes. */
    ACT;

    public boolean atLeast(ConnectionLevel other) {
        return ordinal() >= other.ordinal();
    }

    /** The lower of the two. */
    public ConnectionLevel cap(ConnectionLevel ceiling) {
        return ordinal() <= ceiling.ordinal() ? this : ceiling;
    }
}
