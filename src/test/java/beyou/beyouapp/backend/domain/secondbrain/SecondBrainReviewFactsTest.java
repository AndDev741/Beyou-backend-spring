package beyou.beyouapp.backend.domain.secondbrain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.briefing.dto.GoalAhead;
import beyou.beyouapp.backend.domain.briefing.dto.GoalPace;
import beyou.beyouapp.backend.domain.category.Category;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.goal.GoalStatus;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.secondbrain.SnapshotWindow.Thing;
import beyou.beyouapp.backend.domain.secondbrain.SnapshotWindow.Was;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Area;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Day;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalBehind;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalDone;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalMoved;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Item;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Mood;

/**
 * What a weekly review says about one closed week, rule by rule. The review is stored once and
 * never rewritten, so a rule that is wrong here is wrong on that week's page for good.
 *
 * <p>Which items are slipping and which are steady is the morning dialog's rule
 * ({@code DailyBriefingFactsBuilder}) and is tested with it. Here it is only used.
 */
class SecondBrainReviewFactsTest {

    /** A Monday. The week is the 16th to the 22nd of November, the week before the 9th to the 15th. */
    private static final LocalDate WEEK = LocalDate.of(2026, 11, 16);
    private static final LocalDate SUNDAY = WEEK.plusDays(6);
    private static final LocalDate BEFORE = WEEK.minusDays(7);

    private final SnapshotWindow window = new SnapshotWindow();
    private final List<Goal> goals = new ArrayList<>();
    private final List<GoalAhead> ranked = new ArrayList<>();
    private final Map<LocalDate, Integer> moods = new HashMap<>();
    private Map<UUID, Double> kept;

    private SecondBrainReviewFacts facts() {
        return facts(true, true, true);
    }

    private SecondBrainReviewFacts facts(boolean routinesOn, boolean goalsOn, boolean moodOn) {
        List<RoutineSnapshot> all = window.snapshots();
        return SecondBrainReviewFacts.of(WEEK,
                routinesOn, SecondBrainWeek.between(all, WEEK, SUNDAY),
                SecondBrainWeek.between(all, BEFORE, WEEK.minusDays(1)), window.live(),
                goalsOn, goals, ranked, kept,
                moodOn, moods);
    }

    private Goal goal(String name, double current, double target) {
        Goal goal = new Goal();
        goal.setId(UUID.randomUUID());
        goal.setName(name);
        goal.setUnit("books");
        goal.setCurrentValue(current);
        goal.setTargetValue(target);
        goal.setComplete(false);
        goal.setStatus(GoalStatus.IN_PROGRESS);
        goals.add(goal);
        return goal;
    }

    private Goal completed(String name, LocalDate on) {
        Goal goal = goal(name, 10, 10);
        goal.setComplete(true);
        goal.setStatus(GoalStatus.COMPLETED);
        goal.setCompleteDate(on);
        return goal;
    }

    private void pace(String name, GoalPace pace, long daysRemaining) {
        ranked.add(new GoalAhead(UUID.randomUUID(), name, "icon", 4d, 10d, "books", SUNDAY.plusDays(daysRemaining),
                daysRemaining, 40, 6d, 1.0, 80, pace));
    }

    // ---- the routine ----

    @Test
    @DisplayName("a week with nothing asked has no routine part, and so has a week with ROUTINES off")
    void noRoutineWithNothingAsked() {
        Thing gym = Thing.habit("Gym");
        window.alive(gym, SnapshotWindow.category("Health")).run(BEFORE, gym, 5, 0, 0);
        assertThat(facts().routine()).as("asked the week before only").isNull();
        assertThat(facts().areas()).isEmpty();

        window.on(WEEK, gym, Was.DONE);
        assertThat(facts().routine()).isNotNull();
        assertThat(facts().areas()).hasSize(1);
        assertThat(facts(false, true, true).routine()).as("ROUTINES off").isNull();
        assertThat(facts(false, true, true).areas()).isEmpty();
    }

    @Test
    @DisplayName("the week's totals leave skipped times out of the percent, and its days are seven, Monday first")
    void totalsAndDays() {
        Thing gym = Thing.habit("Gym");
        window.run(BEFORE, gym, 1, 2, 1)
                .on(WEEK, gym, Was.DONE).on(WEEK.plusDays(2), gym, Was.LEFT).on(WEEK.plusDays(2), gym, Was.DONE)
                .on(SUNDAY, gym, Was.SKIPPED)
                .on(SUNDAY.plusDays(1), gym, Was.DONE);

        var routine = facts().routine();

        assertThat(routine.asked()).isEqualTo(4);
        assertThat(routine.checked()).isEqualTo(2);
        assertThat(routine.skipped()).isEqualTo(1);
        assertThat(routine.percent()).as("2 of the 3 that were not skipped").isEqualTo(67);
        assertThat(routine.previousPercent()).as("1 of 3 the week before").isEqualTo(33);
        assertThat(routine.days()).containsExactly(
                new Day(WEEK, 1, 1, 0), new Day(WEEK.plusDays(1), 0, 0, 0), new Day(WEEK.plusDays(2), 2, 1, 0),
                new Day(WEEK.plusDays(3), 0, 0, 0), new Day(WEEK.plusDays(4), 0, 0, 0),
                new Day(WEEK.plusDays(5), 0, 0, 0), new Day(SUNDAY, 1, 0, 1));
    }

    @Test
    @DisplayName("recovered: slipping the week before and done on four of five times now; three of four is not there yet")
    void recoveredAtItsThreshold() {
        Thing back = Thing.habit("Back at 80");
        Thing almost = Thing.habit("Almost at 75");
        Thing neverSlipped = Thing.habit("Never slipped");
        window.run(BEFORE, back, 2, 2, 0).run(BEFORE, almost, 2, 2, 0).run(BEFORE, neverSlipped, 4, 0, 0)
                .run(WEEK, back, 4, 1, 0).run(WEEK, almost, 3, 1, 0).run(WEEK, neverSlipped, 5, 0, 0);

        assertThat(facts().routine().recovered()).containsExactly("Back at 80");
    }

    @Test
    @DisplayName("newly slipping: slipping now and not the week before")
    void newlySlipping() {
        Thing fresh = Thing.habit("Fresh");
        Thing still = Thing.habit("Still");
        Thing brandNew = Thing.habit("Brand new");
        window.run(BEFORE, fresh, 4, 0, 0).run(BEFORE, still, 1, 3, 0)
                .run(WEEK, fresh, 1, 3, 0).run(WEEK, still, 1, 3, 0).run(WEEK, brandNew, 0, 2, 0);

        var routine = facts().routine();

        assertThat(routine.slipping()).extracting(Item::name).containsExactly("Fresh", "Still", "Brand new");
        assertThat(routine.newlySlipping()).as("an item that was not there the week before is new to slipping too")
                .containsExactly("Fresh", "Brand new");
        assertThat(routine.recovered()).isEmpty();
    }

    @Test
    @DisplayName("a review names five slipping, five steady, three recovered and three newly slipping, and counts every steady one")
    void theCaps() {
        for (int i = 1; i <= 6; i++) {
            // Slipping: the higher the number, the more misses, so the order is most missed first.
            window.run(WEEK, Thing.habit("Slip " + i), 0, 1 + i, 0);
            window.run(WEEK, Thing.habit("Steady " + i), 4, 0, 0);
        }
        for (int i = 1; i <= 4; i++) {
            Thing recovered = Thing.habit("Recovered " + i);
            window.run(BEFORE, recovered, 0, 4, 0).run(WEEK, recovered, 3, 0, 0);
        }

        SecondBrainReviewFacts facts = facts();

        assertThat(facts.routine().slipping()).extracting(Item::name)
                .containsExactly("Slip 6", "Slip 5", "Slip 4", "Slip 3", "Slip 2");
        assertThat(facts.routine().steady()).extracting(Item::name)
                .containsExactly("Steady 1", "Steady 2", "Steady 3", "Steady 4", "Steady 5");
        assertThat(facts.steadyCount()).as("the mail says how many, past the five that are named").isEqualTo(6);
        assertThat(facts.routine().recovered()).hasSize(3);
        assertThat(facts.routine().newlySlipping()).hasSize(3);
    }

    // ---- the areas ----

    @Test
    @DisplayName("areas: one week against the week before, the worst first, and only what was asked and not skipped this week")
    void areas() {
        Category health = SnapshotWindow.category("Health");
        Category mind = SnapshotWindow.category("Mind");
        Category money = SnapshotWindow.category("Money");
        Category rest = SnapshotWindow.category("Rest");
        Thing gym = Thing.habit("Gym");
        Thing read = Thing.habit("Read");
        Thing budget = Thing.habit("Budget");
        Thing nap = Thing.habit("Nap");
        window.alive(gym, health).alive(read, mind, health).alive(budget, money).alive(nap, rest)
                .run(BEFORE, gym, 1, 1, 0).run(BEFORE, budget, 2, 0, 0)
                .run(WEEK, gym, 1, 3, 0).run(WEEK, read, 2, 0, 0)
                .run(WEEK, nap, 0, 0, 2);

        assertThat(facts().areas()).containsExactly(
                // Gym 1 of 4 and Read 2 of 2: 3 of 6.
                new Area(health.getId(), "Health", "icon", 50, 50),
                new Area(mind.getId(), "Mind", "icon", 100, null));
    }

    @Test
    void atMostSixAreas() {
        for (int i = 1; i <= 7; i++) {
            Thing thing = Thing.habit("Habit " + i);
            window.alive(thing, SnapshotWindow.category("Area " + i)).on(WEEK, thing, Was.DONE);
        }

        assertThat(facts().areas()).hasSize(6);
    }

    // ---- the goals ----

    @Test
    @DisplayName("completed: the goals whose completion date is inside the week, Monday and Sunday included, oldest first")
    void completedInsideTheWeek() {
        completed("The Sunday before", WEEK.minusDays(1));
        completed("On Sunday", SUNDAY);
        completed("On Monday", WEEK);
        completed("The Monday after", SUNDAY.plusDays(1));
        completed("Completed with no date", null);
        Goal reopened = goal("Reopened", 4, 10);
        reopened.setCompleteDate(WEEK.plusDays(2));

        assertThat(facts().goals().completed()).containsExactly(new GoalDone("On Monday"), new GoalDone("On Sunday"));
    }

    @Test
    void atMostFiveCompletedGoals() {
        for (int i = 1; i <= 6; i++) {
            completed("Done " + i, WEEK.plusDays(i));
        }

        assertThat(facts().goals().completed()).extracting(GoalDone::name)
                .containsExactly("Done 1", "Done 2", "Done 3", "Done 4", "Done 5");
    }

    @Test
    @DisplayName("moved: an open goal whose value differs from what the review before kept, the biggest share of its target first")
    void movedAgainstWhatWasKept() {
        Goal books = goal("Books", 5, 12);
        Goal saving = goal("Saving", 700, 5000);
        Goal still = goal("Standing still", 3, 10);
        Goal back = goal("Went back", 2, 10);
        Goal fresh = goal("New since the last review", 9, 10);
        Goal done = completed("Done", WEEK);
        Goal archived = goal("Archived", 8, 10);
        archived.setArchivedAt(Instant.parse("2026-11-20T10:00:00Z"));

        assertThat(facts().goals().moved()).as("a first review has nothing to compare with").isEmpty();

        kept = new HashMap<>(Map.of(books.getId(), 3d, saving.getId(), 200d, still.getId(), 3d, back.getId(), 3d,
                done.getId(), 4d, archived.getId(), 4d));
        SecondBrainReviewFacts facts = facts();

        assertThat(facts.goals().moved()).containsExactly(
                // 2 of 12 is a bigger step than 500 of 5000 or 1 of 10.
                new GoalMoved("Books", "books", 3d, 5d, 12d),
                new GoalMoved("Saving", "books", 200d, 700d, 5000d),
                new GoalMoved("Went back", "books", 3d, 2d, 10d));
        assertThat(facts.goalValues()).as("what the next review compares with: every open goal, and no other")
                .containsOnly(Map.entry(books.getId(), 5d), Map.entry(saving.getId(), 700d),
                        Map.entry(still.getId(), 3d), Map.entry(back.getId(), 2d), Map.entry(fresh.getId(), 9d));
    }

    @Test
    void atMostFiveMovedGoals() {
        kept = new HashMap<>();
        for (int i = 1; i <= 6; i++) {
            kept.put(goal("Goal " + i, i, 10).getId(), 0d);
        }

        assertThat(facts().goals().moved()).extracting(GoalMoved::name)
                .containsExactly("Goal 6", "Goal 5", "Goal 4", "Goal 3", "Goal 2");
    }

    @Test
    @DisplayName("behind: the first three goals that are behind their pace or past their end, in the order they were ranked")
    void behind() {
        pace("On track", GoalPace.ON_TRACK, 2);
        pace("Overdue", GoalPace.OVERDUE, -3);
        pace("Behind", GoalPace.BEHIND, 5);
        pace("Reached", GoalPace.REACHED, 6);
        pace("Behind too", GoalPace.BEHIND, 9);
        pace("One too many", GoalPace.BEHIND, 12);

        assertThat(facts().goals().behind()).containsExactly(
                new GoalBehind("Overdue", -3), new GoalBehind("Behind", 5), new GoalBehind("Behind too", 9));
    }

    @Test
    @DisplayName("with GOALS off the review has no goals part and keeps no values")
    void goalsOff() {
        completed("Done", WEEK);
        goal("Open", 4, 10);
        pace("Behind", GoalPace.BEHIND, 5);

        SecondBrainReviewFacts facts = facts(true, false, true);

        assertThat(facts.goals()).isNull();
        assertThat(facts.goalValues()).isNull();
    }

    // ---- the mood ----

    @Test
    @DisplayName("mood: the week's average of levels to one decimal, the week before's, and how many days were logged")
    void mood() {
        assertThat(facts().mood()).as("nothing logged").isNull();

        moods.put(BEFORE, 2);
        moods.put(WEEK.minusDays(1), 3);
        assertThat(facts().mood()).as("logged the week before only").isNull();

        moods.put(WEEK, 4);
        moods.put(WEEK.plusDays(3), 5);
        moods.put(SUNDAY, 5);
        moods.put(SUNDAY.plusDays(1), 1);
        assertThat(facts().mood()).isEqualTo(new Mood(4.7, 2.5, 3));
        assertThat(facts(true, true, false).mood()).as("MOOD off").isNull();

        moods.remove(BEFORE);
        moods.remove(WEEK.minusDays(1));
        assertThat(facts().mood()).isEqualTo(new Mood(4.7, null, 3));
    }

    // ---- whether the week is worth a review ----

    @Test
    @DisplayName("worth a review: something asked, a goal completed or a goal moved. A mood, or goals standing still or behind, are not")
    void somethingToSay() {
        moods.put(WEEK, 4);
        Goal still = goal("Standing still", 3, 10);
        pace("Behind", GoalPace.BEHIND, 5);
        kept = new HashMap<>(Map.of(still.getId(), 3d));
        assertThat(facts().mood()).isNotNull();
        assertThat(facts().goals().behind()).hasSize(1);
        assertThat(facts().hasSomethingToSay()).isFalse();
        assertThat(SecondBrainReviewFacts.NOTHING.hasSomethingToSay()).isFalse();

        kept.put(still.getId(), 2d);
        assertThat(facts().hasSomethingToSay()).as("a goal moved").isTrue();

        kept.put(still.getId(), 3d);
        Goal done = completed("Done", WEEK.plusDays(1));
        assertThat(facts().hasSomethingToSay()).as("a goal was completed").isTrue();

        goals.remove(done);
        Thing gym = Thing.habit("Gym");
        window.on(SUNDAY, gym, Was.LEFT);
        assertThat(facts().hasSomethingToSay()).as("something was asked, even if it was not done").isTrue();
    }
}
