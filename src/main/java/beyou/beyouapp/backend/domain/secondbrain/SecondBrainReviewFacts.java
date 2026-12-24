package beyou.beyouapp.backend.domain.secondbrain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder.ItemTally;
import beyou.beyouapp.backend.domain.briefing.WeekSignals;
import beyou.beyouapp.backend.domain.briefing.dto.GoalAhead;
import beyou.beyouapp.backend.domain.briefing.dto.GoalPace;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.goal.GoalStatus;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.AreaCount;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Live;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Tally;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Area;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Day;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalBehind;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalDone;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalMoved;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Goals;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Item;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Mood;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Routine;

/**
 * One closed week in numbers: what a weekly review keeps in its {@code facts} column, and what
 * the page computes for the last closed week to decide whether a review is due.
 *
 * <p>The first four components are the review as the clients read it. The last two never leave
 * the server.
 *
 * <p>Stored as JSON and read back by component name, so a component must not be renamed. One
 * added later has to be a nullable type: Jackson 3 refuses a row that lacks a primitive, and
 * {@code SecondBrainReviews} would then serve every older review without its numbers.
 * {@code steadyCount} is an {@code int} only because every row has had it since the first.
 *
 * @param routine     null when ROUTINES was off or nothing was asked that week
 * @param goals       null when GOALS was off
 * @param areas       empty when ROUTINES was off
 * @param mood        null when MOOD was off or no level was logged that week
 * @param steadyCount server only: how many items were steady, where {@code routine.steady}
 *                    names at most {@link #MAX_STEADY}. The review mail says the number
 * @param goalValues  server only: the value every open goal had when the review was written,
 *                    by goal id. The next review compares against it to say which goals moved.
 *                    Null when GOALS was off
 */
public record SecondBrainReviewFacts(
    Routine routine,
    Goals goals,
    List<Area> areas,
    Mood mood,
    int steadyCount,
    Map<UUID, Double> goalValues
) {

    /** How many slipping and steady items a review names. */
    static final int MAX_SLIPPING = 5;
    static final int MAX_STEADY = 5;
    /** How many recovered and newly slipping names. */
    static final int MAX_RECOVERED = 3;
    static final int MAX_NEWLY_SLIPPING = 3;
    /** Recovered: slipping the week before, and done on at least this share of its times now. */
    static final int RECOVERED_MIN_PERCENT = 80;
    static final int MAX_GOALS_COMPLETED = 5;
    static final int MAX_GOALS_MOVED = 5;
    static final int MAX_GOALS_BEHIND = 3;
    static final int MAX_AREAS = 6;

    /** What an unreadable {@code facts} column degrades to: a review with nothing in it. */
    static final SecondBrainReviewFacts NOTHING = new SecondBrainReviewFacts(null, null, List.of(), null, 0, null);

    /**
     * Whether the week is worth a review: something was asked on the routine, or a goal was
     * completed or moved. A week with only a mood, or only goals standing still, gets none; a
     * review that says "nothing happened" every Monday teaches a person to stop opening it.
     *
     * <p>The one definition. The page's {@code reviewDue}, the write route's 204 and the coach
     * pass all ask this.
     */
    public boolean hasSomethingToSay() {
        return routine != null
                || (goals != null && (!goals.completed().isEmpty() || !goals.moved().isEmpty()));
    }

    /**
     * The week beginning on {@code weekStart}, from rows the caller already read.
     *
     * <p>A source that is off arrives here as an empty list and the matching flag false, and
     * its part of the review is null or empty. Nothing here queries anything.
     *
     * @param week       the week's snapshots, oldest first; empty with ROUTINES off
     * @param weekBefore the snapshots of the seven days before it
     * @param live       the habits and tasks that exist now, for the categories
     * @param goals      every goal of the account; empty with GOALS off
     * @param ranked     its open goals with their pace as of {@code today}
     * @param kept       what the previous stored review kept in {@link #goalValues}, or null on
     *                   a first review, and then no goal has moved
     * @param moods      mood levels by day; empty with MOOD off
     */
    static SecondBrainReviewFacts of(LocalDate weekStart,
            boolean routinesOn, List<RoutineSnapshot> week, List<RoutineSnapshot> weekBefore, Live live,
            boolean goalsOn, List<Goal> goals, List<GoalAhead> ranked, Map<UUID, Double> kept,
            boolean moodOn, Map<LocalDate, Integer> moods) {
        LocalDate weekEnd = SecondBrainWeek.endOf(weekStart);

        Routine routine = null;
        int steadyCount = 0;
        List<Area> areas = List.of();
        if (routinesOn) {
            Tally total = SecondBrainWeek.tally(week);
            if (total.asked() > 0) {
                List<ItemTally> items = DailyBriefingFactsBuilder.tallyItems(week);
                Set<String> slippingBefore = new HashSet<>();
                DailyBriefingFactsBuilder.tallyItems(weekBefore).stream()
                        .filter(item -> DailyBriefingFactsBuilder.isSlipping(item.pattern()))
                        .forEach(item -> slippingBefore.add(item.key()));

                List<ItemTally> slipping = items.stream()
                        .filter(item -> DailyBriefingFactsBuilder.isSlipping(item.pattern()))
                        .sorted(Comparator.comparing(ItemTally::pattern, DailyBriefingFactsBuilder.MOST_MISSED_FIRST))
                        .toList();
                List<ItemTally> steady = items.stream()
                        .filter(item -> DailyBriefingFactsBuilder.isSteady(item.pattern()))
                        .sorted(Comparator.comparing(ItemTally::pattern, DailyBriefingFactsBuilder.MOST_ASKED_FIRST))
                        .toList();
                steadyCount = steady.size();

                routine = new Routine(total.asked(), total.checked(), total.skipped(), total.percent(),
                        SecondBrainWeek.tally(weekBefore).percent(),
                        days(weekStart, week),
                        slipping.stream().limit(MAX_SLIPPING).map(item -> item(item.pattern())).toList(),
                        steady.stream().limit(MAX_STEADY).map(item -> item(item.pattern())).toList(),
                        items.stream()
                                .filter(item -> slippingBefore.contains(item.key()))
                                .filter(item -> item.pattern().checked() * 100
                                        >= RECOVERED_MIN_PERCENT * item.pattern().asked())
                                .limit(MAX_RECOVERED).map(item -> item.pattern().name()).toList(),
                        slipping.stream()
                                .filter(item -> !slippingBefore.contains(item.key()))
                                .limit(MAX_NEWLY_SLIPPING).map(item -> item.pattern().name()).toList());
            }
            areas = areas(week, weekBefore, live);
        }

        Goals goalFacts = null;
        Map<UUID, Double> goalValues = null;
        if (goalsOn) {
            goalValues = new LinkedHashMap<>();
            List<GoalMoved> moved = new ArrayList<>();
            for (Goal goal : goals) {
                if (!isOpen(goal)) {
                    continue;
                }
                double now = goal.getCurrentValue() == null ? 0d : goal.getCurrentValue();
                goalValues.put(goal.getId(), now);
                Double before = kept == null ? null : kept.get(goal.getId());
                if (before != null && Double.compare(before, now) != 0) {
                    moved.add(new GoalMoved(goal.getName(), goal.getUnit(), before, now,
                            goal.getTargetValue() == null ? 0d : goal.getTargetValue()));
                }
            }
            // The biggest step first, as a share of the target, so "5 of 12 books" outranks
            // "200 of 5000 saved".
            moved.sort(Comparator.comparingDouble(SecondBrainReviewFacts::step).reversed()
                    .thenComparing(GoalMoved::name));

            goalFacts = new Goals(
                    goals.stream()
                            .filter(goal -> Boolean.TRUE.equals(goal.getComplete()) && goal.getCompleteDate() != null
                                    && !goal.getCompleteDate().isBefore(weekStart)
                                    && !goal.getCompleteDate().isAfter(weekEnd))
                            .sorted(Comparator.comparing(Goal::getCompleteDate).thenComparing(Goal::getName))
                            .limit(MAX_GOALS_COMPLETED).map(goal -> new GoalDone(goal.getName())).toList(),
                    moved.stream().limit(MAX_GOALS_MOVED).toList(),
                    ranked.stream()
                            .filter(goal -> goal.pace() == GoalPace.BEHIND || goal.pace() == GoalPace.OVERDUE)
                            .limit(MAX_GOALS_BEHIND)
                            .map(goal -> new GoalBehind(goal.name(), goal.daysRemaining())).toList());
        }

        Mood mood = null;
        if (moodOn) {
            Double average = DailyBriefingFactsBuilder.averageMood(moods, weekStart, weekEnd);
            if (average != null) {
                int daysLogged = (int) moods.keySet().stream()
                        .filter(day -> !day.isBefore(weekStart) && !day.isAfter(weekEnd)).count();
                mood = new Mood(average, DailyBriefingFactsBuilder.averageMood(
                        moods, weekStart.minusDays(7), weekStart.minusDays(1)), daysLogged);
            }
        }

        return new SecondBrainReviewFacts(routine, goalFacts, areas, mood, steadyCount, goalValues);
    }

    /** Exactly seven days, Monday first. A day with no snapshot is three zeros. */
    private static List<Day> days(LocalDate weekStart, List<RoutineSnapshot> week) {
        Map<LocalDate, Tally> byDay = SecondBrainWeek.tallyByDay(week);
        List<Day> days = new ArrayList<>();
        for (int offset = 0; offset < 7; offset++) {
            LocalDate date = weekStart.plusDays(offset);
            Tally tally = byDay.getOrDefault(date, Tally.NONE);
            days.add(new Day(date, tally.asked(), tally.checked(), tally.skipped()));
        }
        return days;
    }

    private static Item item(WeekSignals.ItemPattern pattern) {
        return new Item(pattern.name(), pattern.asked(), pattern.checked(), pattern.skipped());
    }

    /**
     * This week against the week before, one week each: only categories with something asked
     * and not skipped this week, the worst first.
     */
    private static List<Area> areas(List<RoutineSnapshot> week, List<RoutineSnapshot> weekBefore, Live live) {
        Map<UUID, AreaCount> before = SecondBrainWeek.areaCounts(weekBefore, live);
        return SecondBrainWeek.areaCounts(week, live).values().stream()
                .map(count -> {
                    AreaCount earlier = before.get(count.category().getId());
                    return new Area(count.category().getId(), count.category().getName(),
                            count.category().getIconId(), count.percent(),
                            earlier == null ? null : earlier.percent());
                })
                .sorted(Comparator.comparing(Area::percent).thenComparing(Area::name))
                .limit(MAX_AREAS)
                .toList();
    }

    /** Still in play: not completed and not put away. An end date is not needed to move. */
    private static boolean isOpen(Goal goal) {
        return goal.getStatus() != GoalStatus.COMPLETED
                && !Boolean.TRUE.equals(goal.getComplete())
                && goal.getArchivedAt() == null;
    }

    private static double step(GoalMoved goal) {
        return goal.target() > 0 ? Math.abs(goal.to() - goal.from()) / goal.target() : Math.abs(goal.to() - goal.from());
    }
}
