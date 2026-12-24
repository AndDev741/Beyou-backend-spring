package beyou.beyouapp.backend.domain.secondbrain.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One week's closing, as the page, the data export and the assistant read it.
 *
 * <p>Every number is the week as it stood when the review was written. A check made later for
 * one of its days does not change a stored review: the person already read that week.
 *
 * <p>The nested records are also what the {@code facts} column stores (see
 * {@code SecondBrainReviewFacts}), so a field added here is a field added to every review
 * written from then on, and one removed here is dropped from the old ones when they are read.
 *
 * @param weekStart         the Monday
 * @param weekEnd           its Sunday
 * @param routine           null when ROUTINES was off or nothing was asked that week
 * @param goals             null when GOALS was off
 * @param areas             empty when ROUTINES was off
 * @param mood              null when MOOD was off or no level was logged that week
 * @param text              the model's paragraph; null when the AI side was not in use or the
 *                          call failed
 * @param intention         what the person said they want from the week after this one
 * @param previousIntention the intention kept on the review of the week before this one, so
 *                          the page can say "last week you said"; null with none
 * @param seenAt            when the person first saw this review on the page; null until then
 */
public record SecondBrainWeeklyReviewDTO(
    UUID id,
    LocalDate weekStart,
    LocalDate weekEnd,
    Routine routine,
    Goals goals,
    List<Area> areas,
    Mood mood,
    String text,
    String intention,
    String previousIntention,
    Instant seenAt,
    Instant createdAt
) {

    /**
     * The week's routine.
     *
     * @param asked           times an item came up, skips included
     * @param percent         checked over asked without the skips; null when everything asked
     *                        was skipped
     * @param previousPercent the same for the week before; null when nothing was asked then
     * @param days            exactly seven, Monday first, zeros for a day with no snapshot
     * @param slipping        the briefing's slipping rule applied to this week
     * @param steady          items done every time they came up
     * @param recovered       names of items that were slipping the week before and were kept
     *                        this week
     * @param newlySlipping   names of items slipping this week that were not the week before
     */
    public record Routine(
        int asked,
        int checked,
        int skipped,
        Integer percent,
        Integer previousPercent,
        List<Day> days,
        List<Item> slipping,
        List<Item> steady,
        List<String> recovered,
        List<String> newlySlipping
    ) {}

    public record Day(LocalDate date, int asked, int checked, int skipped) {}

    public record Item(String name, int asked, int checked, int skipped) {}

    /**
     * The week's goals.
     *
     * @param completed goals whose completion date falls inside the week
     * @param moved     open goals whose value differs from what the previous stored review
     *                  kept; empty on a first review
     * @param behind    goals behind their pace or past their end date when the review was written
     */
    public record Goals(List<GoalDone> completed, List<GoalMoved> moved, List<GoalBehind> behind) {}

    public record GoalDone(String name) {}

    public record GoalMoved(String name, String unit, double from, double to, double target) {}

    /** @param daysRemaining days to the end date when the review was written, negative once it passed */
    public record GoalBehind(String name, long daysRemaining) {}

    /**
     * One category this week against the week before, counted like the areas block.
     *
     * @param previousPercent null when none of its items was asked the week before
     */
    public record Area(UUID categoryId, String name, String iconId, Integer percent, Integer previousPercent) {}

    /**
     * Mood levels only, never the journal.
     *
     * @param average         mean of the levels logged in the week, one decimal
     * @param previousAverage the same for the week before; null when none was logged then
     * @param daysLogged      how many of the week's seven days carry a level
     */
    public record Mood(double average, Double previousAverage, int daysLogged) {}
}
