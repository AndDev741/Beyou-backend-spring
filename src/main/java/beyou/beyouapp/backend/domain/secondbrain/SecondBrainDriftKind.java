package beyou.beyouapp.backend.domain.secondbrain;

/**
 * What a person is moving away from right now. Computed on every read and never stored. The
 * names are on the wire, and the declaration order is the order the list is given in.
 */
public enum SecondBrainDriftKind {
    /** Several days in a row with routine items asked and none checked. */
    GONE_QUIET,
    /** A habit the person was keeping that slipped over the last seven days. */
    HABIT_SLIPPING,
    /** A goal behind its pace close to its end date, or just past it. */
    GOAL_BEHIND
}
