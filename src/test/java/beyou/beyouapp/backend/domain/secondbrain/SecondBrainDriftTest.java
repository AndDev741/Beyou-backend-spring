package beyou.beyouapp.backend.domain.secondbrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.briefing.dto.GoalAhead;
import beyou.beyouapp.backend.domain.briefing.dto.GoalPace;
import beyou.beyouapp.backend.domain.secondbrain.SnapshotWindow.Thing;
import beyou.beyouapp.backend.domain.secondbrain.SnapshotWindow.Was;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;

/**
 * Each drift rule at its threshold. Drift is what the page, the morning dialog and the mails
 * all name, so a rule that loosens here turns into a person being asked "did you stop?" about
 * something they never started.
 */
class SecondBrainDriftTest {

    /** A Wednesday. The seven recent days are the 18th to the 24th, the 21 before them start on October 28th. */
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    private static final LocalDate YESTERDAY = TODAY.minusDays(1);
    private static final LocalDate RECENT_FIRST = TODAY.minusDays(7);
    private static final LocalDate BEFORE_FIRST = TODAY.minusDays(28);
    private static final LocalDate BEFORE_LAST = RECENT_FIRST.minusDays(1);

    private final SnapshotWindow window = new SnapshotWindow();
    private final Thing gym = Thing.habit("Gym");

    private List<SecondBrainDriftItemDTO> find(GoalAhead... goals) {
        return SecondBrainDrift.find(window.snapshots(), TODAY, window.live(), List.of(goals));
    }

    private static GoalAhead goal(String name, GoalPace pace, long daysRemaining) {
        return new GoalAhead(UUID.randomUUID(), name, "icon", 4d, 10d, "books", TODAY.plusDays(daysRemaining),
                daysRemaining, 40, 6d, 1.0, 80, pace);
    }

    /** Gym as a kept habit: it came up {@code done + left} times before the recent week. */
    private void keptBefore(Thing thing, int done, int left) {
        window.run(BEFORE_FIRST, thing, done, left, 0);
    }

    /** Slipping in the recent week without three silent days at its end: two left, then two done. */
    private void slippingNow(Thing thing) {
        window.on(RECENT_FIRST, thing, Was.LEFT).on(RECENT_FIRST.plusDays(1), thing, Was.LEFT)
                .on(RECENT_FIRST.plusDays(2), thing, Was.DONE).on(YESTERDAY, thing, Was.DONE);
    }

    @Test
    void theWindowIsTheSevenRecentDaysAndTheTwentyOneBefore() {
        assertThat(SecondBrainDrift.windowStart(TODAY)).isEqualTo(BEFORE_FIRST);
        assertThat(SecondBrainDrift.WINDOW_DAYS).isEqualTo(28);
        assertThat(find()).as("no history, no drift").isEmpty();
    }

    // ---- GONE_QUIET ----

    @Test
    @DisplayName("GONE_QUIET: three days in a row ending yesterday with nothing checked; two are a weekend")
    void goneQuietNeedsThreeDays() {
        window.alive(gym).run(YESTERDAY.minusDays(1), gym, 0, 2, 0);
        assertThat(find()).isEmpty();

        window.on(YESTERDAY.minusDays(2), gym, Was.LEFT);
        assertThat(find()).containsExactly(
                new SecondBrainDriftItemDTO(SecondBrainDriftKind.GONE_QUIET, null, null, null, null, null, null, 3));
    }

    @Test
    @DisplayName("GONE_QUIET: the run ends at a day with something checked, with everything skipped, or with no routine")
    void whatEndsAQuietRun() {
        Thing read = Thing.habit("Read");
        window.alive(gym).alive(read)
                .run(YESTERDAY.minusDays(4), gym, 0, 5, 0)
                .on(YESTERDAY.minusDays(3), read, Was.DONE);
        assertThat(find()).extracting(SecondBrainDriftItemDTO::kind, SecondBrainDriftItemDTO::days)
                .as("something was checked four days back, so the silence is three days long")
                .containsExactly(tuple(SecondBrainDriftKind.GONE_QUIET, 3));

        SnapshotWindow skipped = new SnapshotWindow().alive(gym)
                .on(YESTERDAY.minusDays(3), gym, Was.LEFT)
                .on(YESTERDAY.minusDays(2), gym, Was.SKIPPED)
                .run(YESTERDAY.minusDays(1), gym, 0, 2, 0);
        assertThat(SecondBrainDrift.find(skipped.snapshots(), TODAY, skipped.live(), List.of()))
                .as("a day with everything skipped asked nothing of the person").isEmpty();

        SnapshotWindow noRoutine = new SnapshotWindow().alive(gym)
                .on(YESTERDAY.minusDays(3), gym, Was.LEFT)
                .run(YESTERDAY.minusDays(1), gym, 0, 2, 0);
        assertThat(SecondBrainDrift.find(noRoutine.snapshots(), TODAY, noRoutine.live(), List.of()))
                .as("no routine ran three days back").isEmpty();
    }

    // ---- HABIT_SLIPPING ----

    @Test
    @DisplayName("HABIT_SLIPPING: slipping this week, and kept before on three of five times")
    void habitSlippingAtItsThresholds() {
        window.alive(gym, "Gym at dawn");
        keptBefore(gym, 3, 2);
        slippingNow(gym);

        assertThat(find()).containsExactly(new SecondBrainDriftItemDTO(SecondBrainDriftKind.HABIT_SLIPPING,
                SecondBrainSubjectType.HABIT, gym.id(), "Gym at dawn", 4, 2, null, null));
    }

    @Test
    @DisplayName("HABIT_SLIPPING: done on four of seven times before is 57%, which was never keeping it")
    void aHabitNeverKeptIsNotDrifting() {
        window.alive(gym);
        keptBefore(gym, 4, 3);
        slippingNow(gym);

        assertThat(find()).isEmpty();
    }

    @Test
    @DisplayName("HABIT_SLIPPING: two times before are not a habit yet, and a time older than the window is not read")
    void aHabitNeedsThreeTimesBefore() {
        window.alive(gym).on(BEFORE_FIRST.minusDays(1), gym, Was.DONE);
        keptBefore(gym, 2, 0);
        slippingNow(gym);
        assertThat(find()).isEmpty();

        // A third time on the last day that counts as "before".
        window.on(BEFORE_LAST, gym, Was.DONE);
        assertThat(find()).extracting(SecondBrainDriftItemDTO::kind)
                .containsExactly(SecondBrainDriftKind.HABIT_SLIPPING);
    }

    @Test
    @DisplayName("HABIT_SLIPPING: a habit doing fine this week, a deleted habit and a task are not drift")
    void whatIsNotAHabitSlipping() {
        Thing fine = Thing.habit("Fine");
        Thing deleted = Thing.habit("Deleted");
        Thing inbox = Thing.task("Clear the inbox");
        window.alive(fine).alive(inbox);
        for (Thing thing : List.of(fine, deleted, inbox)) {
            keptBefore(thing, 5, 0);
        }
        // One miss in four is under the slipping rule.
        window.on(RECENT_FIRST, fine, Was.LEFT).run(RECENT_FIRST.plusDays(1), fine, 3, 0, 0);
        slippingNow(deleted);
        slippingNow(inbox);

        assertThat(find()).isEmpty();
    }

    // ---- GOAL_BEHIND ----

    @Test
    @DisplayName("GOAL_BEHIND: behind with 14 days left or overdue by 14; a day further either way is not drift")
    void goalBehindAtItsThresholds() {
        GoalAhead closing = goal("Closing in", GoalPace.BEHIND, 14);
        GoalAhead overdue = goal("Just overdue", GoalPace.OVERDUE, -14);

        assertThat(find(
                goal("Far off", GoalPace.BEHIND, 15),
                closing,
                goal("Long gone", GoalPace.OVERDUE, -15),
                overdue,
                goal("On track", GoalPace.ON_TRACK, 3),
                goal("Reached", GoalPace.REACHED, 3)))
                .containsExactly(
                        new SecondBrainDriftItemDTO(SecondBrainDriftKind.GOAL_BEHIND, SecondBrainSubjectType.GOAL,
                                closing.id(), "Closing in", null, null, 14L, null),
                        new SecondBrainDriftItemDTO(SecondBrainDriftKind.GOAL_BEHIND, SecondBrainSubjectType.GOAL,
                                overdue.id(), "Just overdue", null, null, -14L, null));
    }

    // ---- the list ----

    @Test
    @DisplayName("at most three: the silence first, then habits with the lowest share done, then goals by nearest end")
    void orderAndCap() {
        Thing read = Thing.habit("Read");
        window.alive(gym).alive(read);
        keptBefore(gym, 5, 0);
        keptBefore(read, 5, 0);
        // Gym: 1 of 4. Read: 0 of 3. The last three days are silent.
        window.on(RECENT_FIRST, gym, Was.DONE).run(YESTERDAY.minusDays(2), gym, 0, 3, 0)
                .run(YESTERDAY.minusDays(2), read, 0, 3, 0);
        GoalAhead soon = goal("Soon", GoalPace.OVERDUE, -2);
        GoalAhead later = goal("Later", GoalPace.BEHIND, 5);

        assertThat(find(later, soon)).extracting(SecondBrainDriftItemDTO::kind, SecondBrainDriftItemDTO::name)
                .containsExactly(
                        tuple(SecondBrainDriftKind.GONE_QUIET, null),
                        tuple(SecondBrainDriftKind.HABIT_SLIPPING, "Read"),
                        tuple(SecondBrainDriftKind.HABIT_SLIPPING, "Gym"));

        // With ROUTINES off there are no snapshots, and the goals take the list.
        assertThat(SecondBrainDrift.find(List.of(), TODAY, SecondBrainWeek.Live.NONE, List.of(later, soon)))
                .extracting(SecondBrainDriftItemDTO::name).containsExactly("Soon", "Later");
    }
}
