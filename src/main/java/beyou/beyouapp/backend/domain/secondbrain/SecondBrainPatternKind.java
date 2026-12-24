package beyou.beyouapp.backend.domain.secondbrain;

/**
 * What eight closed weeks can show that one week cannot. Computed on every read and never
 * stored, so there is no CHECK to keep in step. The names are on the wire: both clients word
 * each kind, so a rename is a contract change.
 *
 * <p>Declared in the order the page lists them (see {@link SecondBrainPatterns}): what is going
 * wrong first, what is going well last.
 */
public enum SecondBrainPatternKind {
    /** An item mostly not done on one weekday and mostly done on the others. */
    WEEKDAY_MISS,
    /** An item done much less in the later four weeks than in the earlier four. */
    FALLING,
    /** An item skipped on most of the times it came up in the later four weeks. */
    OFTEN_SKIPPED,
    /** A category done much less in the later four weeks than in the earlier four. */
    AREA_FALLING,
    /** The routine goes differently on low-mood days than on good ones. */
    MOOD_LINK,
    /** An item done much more in the later four weeks than in the earlier four. */
    RISING,
    /** A category done much more in the later four weeks than in the earlier four. */
    AREA_RISING,
    /** An item done every time for several closed weeks in a row. */
    LONG_STEADY
}
