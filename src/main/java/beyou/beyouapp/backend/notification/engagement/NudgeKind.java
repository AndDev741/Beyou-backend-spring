package beyou.beyouapp.backend.notification.engagement;

/**
 * The mails nobody asked for that exist: the engagement nudges, and the two the Second Brain
 * coach pass sends to an account that opted in.
 *
 * <p><b>Adding a value here is not enough.</b> {@code notification_sends.kind} carries a
 * CHECK constraint listing these names ({@code ck_notification_sends_kind}, last widened in
 * V49), so a new value needs a migration alongside it. Without one every send of the new kind
 * fails on insert, at send time, inside a scheduled job nobody is watching: the mail has
 * already gone out by then, nothing records it, and the next pass sends it again.
 *
 * <p>The name is stored, not the ordinal, so these may be reordered but not renamed: a
 * rename orphans every row already written and silently re-opens the per-day dedupe for
 * accounts that already received the mail.
 */
public enum NudgeKind {

    /**
     * The oldest day still open for a retroactive check is about to fall out of the
     * backfill window.
     *
     * <p>This is the one nudge in the product with a real, quantified deadline behind it
     * rather than an invented one: {@code XpDecayCalculator} already reduces what a late
     * check earns, and {@code RoutineSnapshotScheduler.MAX_BACKFILL_DAYS} closes the day
     * for good. The mail reports a cost that exists whether or not anybody is told about
     * it.
     */
    XP_RECOVERY_WINDOW,

    /**
     * A streak that is at or near the account's own record has something scheduled today
     * and nothing checked yet.
     *
     * <p>Deliberately not "you have not checked anything today", which is the same query
     * with none of the meaning: for an account with no run going, that mail is a
     * reprimand for a day that is still in progress. Tied to the record, it is a warning
     * about losing something the person actually built.
     */
    STREAK_RECORD_AT_RISK,

    /**
     * The week's closing, mailed once after the week ends to an account that turned Second
     * Brain mail on and has not opened the review on the page. Sent by
     * {@code SecondBrainCoachService}, never through {@code NudgeEligibility}: it has its own
     * switch ({@code second_brain_email}) and shares only the send log and the daily cap.
     */
    SECOND_BRAIN_WEEKLY_REVIEW,

    /**
     * A drift question the person left unanswered in the app for two days. Same sender and
     * same switch as the weekly review.
     */
    SECOND_BRAIN_DRIFT
}
