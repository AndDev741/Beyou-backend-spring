package beyou.beyouapp.backend.domain.secondbrain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder.ItemTally;
import beyou.beyouapp.backend.domain.briefing.WeekSignals;
import beyou.beyouapp.backend.domain.briefing.dto.GoalAhead;
import beyou.beyouapp.backend.domain.briefing.dto.GoalPace;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Live;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.LiveItem;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Tally;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;

/**
 * What a person is moving away from right now: days with nothing checked, a habit they were
 * keeping and stopped, a goal behind its pace with the end in sight.
 *
 * <p>The page, the morning dialog, the assistant and the coach pass all read this one list, so
 * a thing is drifting everywhere or nowhere. Every threshold is a constant of this class and is
 * used nowhere else.
 *
 * <p>Drift is a change, and that is the whole difference from the slipping list: a habit that
 * was never kept is slipping every week and drifting never. Asking somebody "did you stop?"
 * about a thing they never started is how a page teaches people to ignore its questions.
 *
 * <p>Computed from numbers on every read and never stored.
 */
final class SecondBrainDrift {

    /** How many items the list carries. It heads the page and rides in the morning dialog. */
    static final int MAX = 3;

    /** The days a habit is judged over: the seven ending yesterday, like the routine block. */
    static final int RECENT_DAYS = 7;
    /** The days before those in which the habit has to have been kept. */
    static final int KEPT_BEFORE_DAYS = 21;
    /**
     * Every day drift looks at, ending yesterday. Callers read exactly this many days, which is
     * also the most a GONE_QUIET run can count: the page and the morning dialog would otherwise
     * report different lengths for the same silence.
     */
    static final int WINDOW_DAYS = RECENT_DAYS + KEPT_BEFORE_DAYS;

    /** HABIT_SLIPPING: times the habit came up in the days before, skips included. */
    static final int KEPT_MIN_TIMES = 3;
    /** HABIT_SLIPPING: share of those times it was done, in percent. */
    static final int KEPT_MIN_PERCENT = 60;

    /** GONE_QUIET: days in a row, ending yesterday. Two is a weekend. */
    static final int QUIET_MIN_DAYS = 3;

    /**
     * GOAL_BEHIND: a goal behind its pace counts with at most this many days left, and an
     * overdue one for this many days past its end. The briefing's horizon, for its reason:
     * further out it is a plan, and further back it was left, not missed.
     */
    static final int GOAL_DAYS = DailyBriefingFactsBuilder.GOAL_HORIZON_DAYS;

    private SecondBrainDrift() {}

    /** The first day of the window that ends the day before {@code today}. */
    static LocalDate windowStart(LocalDate today) {
        return today.minusDays(WINDOW_DAYS);
    }

    /**
     * The drift list, at most {@link #MAX}: GONE_QUIET first, then habits with the lowest share
     * done first, then goals with the nearest end first.
     *
     * @param window     snapshots from {@link #windowStart} to yesterday only, oldest first.
     *                   Empty with ROUTINES off, and then there is no routine drift
     * @param live       the habits that exist now
     * @param goalsAhead the goals the page shows. Empty with GOALS off
     */
    static List<SecondBrainDriftItemDTO> find(List<RoutineSnapshot> window, LocalDate today, Live live,
                                              List<GoalAhead> goalsAhead) {
        List<SecondBrainDriftItemDTO> drift = new ArrayList<>();
        SecondBrainDriftItemDTO quiet = goneQuiet(window, today);
        if (quiet != null) {
            drift.add(quiet);
        }
        drift.addAll(habitsSlipping(window, today, live));
        drift.addAll(goalsBehind(goalsAhead));
        return drift.stream().limit(MAX).toList();
    }

    /**
     * At least {@link #QUIET_MIN_DAYS} days in a row ending yesterday, each with something
     * asked and not skipped, and nothing checked. Calendar days: a day with no routine, or with
     * everything skipped, ends the run, because nothing was asked of the person that day.
     */
    private static SecondBrainDriftItemDTO goneQuiet(List<RoutineSnapshot> window, LocalDate today) {
        Map<LocalDate, Tally> byDay = SecondBrainWeek.tallyByDay(window);
        int days = 0;
        for (LocalDate day = today.minusDays(1); !day.isBefore(windowStart(today)); day = day.minusDays(1)) {
            Tally tally = byDay.get(day);
            if (tally == null || tally.answered() == 0 || tally.checked() > 0) {
                break;
            }
            days++;
        }
        return days < QUIET_MIN_DAYS ? null
                : new SecondBrainDriftItemDTO(SecondBrainDriftKind.GONE_QUIET, null, null, null, null, null, null, days);
    }

    /**
     * A habit that still exists, slipping over the seven days ending yesterday by the
     * briefing's own rule ({@link DailyBriefingFactsBuilder#isSlipping}), that came up at least
     * {@link #KEPT_MIN_TIMES} times in the {@link #KEPT_BEFORE_DAYS} days before and was done
     * on at least {@link #KEPT_MIN_PERCENT} percent of them.
     *
     * <p>The rule is applied to every item, not to the three the briefing names: its list is
     * cut for a sentence, and a slipping task would otherwise take a slot a habit needs here.
     */
    private static List<SecondBrainDriftItemDTO> habitsSlipping(List<RoutineSnapshot> window, LocalDate today,
                                                               Live live) {
        LocalDate recentStart = today.minusDays(RECENT_DAYS);
        Map<String, WeekSignals.ItemPattern> before = new HashMap<>();
        DailyBriefingFactsBuilder
                .tallyItems(SecondBrainWeek.between(window, windowStart(today), recentStart.minusDays(1)))
                .forEach(item -> before.put(item.key(), item.pattern()));

        record Slipping(SecondBrainDriftItemDTO item, int asked, int checked) {}
        List<Slipping> slipping = new ArrayList<>();
        for (ItemTally item : DailyBriefingFactsBuilder
                .tallyItems(SecondBrainWeek.between(window, recentStart, today.minusDays(1)))) {
            LiveItem habit = item.type() == SnapshotItemType.HABIT
                    ? live.of(SnapshotItemType.HABIT, item.itemId()) : null;
            WeekSignals.ItemPattern earlier = before.get(item.key());
            if (habit == null || earlier == null || !DailyBriefingFactsBuilder.isSlipping(item.pattern())
                    || earlier.asked() < KEPT_MIN_TIMES
                    || earlier.checked() * 100 < KEPT_MIN_PERCENT * earlier.asked()) {
                continue;
            }
            WeekSignals.ItemPattern recent = item.pattern();
            slipping.add(new Slipping(new SecondBrainDriftItemDTO(SecondBrainDriftKind.HABIT_SLIPPING,
                    SecondBrainSubjectType.HABIT, item.itemId(), habit.name(),
                    recent.asked(), recent.checked(), null, null), recent.asked(), recent.checked()));
        }
        // Lowest share done first, compared as fractions so no rounding decides the order.
        Comparator<Slipping> lowestShareFirst =
                (a, b) -> Integer.compare(a.checked() * b.asked(), b.checked() * a.asked());
        slipping.sort(lowestShareFirst
                .thenComparing(Comparator.comparingInt((Slipping one) -> one.asked() - one.checked()).reversed())
                .thenComparing(one -> one.item().name()));
        return slipping.stream().map(Slipping::item).toList();
    }

    /**
     * A goal the page shows that is behind its pace with at most {@link #GOAL_DAYS} days left,
     * or past its end date by at most that many. Nearest end first.
     */
    private static List<SecondBrainDriftItemDTO> goalsBehind(List<GoalAhead> goalsAhead) {
        return goalsAhead.stream()
                .filter(goal -> (goal.pace() == GoalPace.BEHIND && goal.daysRemaining() <= GOAL_DAYS)
                        || (goal.pace() == GoalPace.OVERDUE && goal.daysRemaining() >= -GOAL_DAYS))
                .sorted(Comparator.comparingLong((GoalAhead goal) -> Math.abs(goal.daysRemaining()))
                        .thenComparing(GoalAhead::name))
                .map(goal -> new SecondBrainDriftItemDTO(SecondBrainDriftKind.GOAL_BEHIND,
                        SecondBrainSubjectType.GOAL, goal.id(), goal.name(), null, null,
                        goal.daysRemaining(), null))
                .toList();
    }
}
