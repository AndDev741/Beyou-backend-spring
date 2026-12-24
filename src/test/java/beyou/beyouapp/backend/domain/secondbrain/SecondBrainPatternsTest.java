package beyou.beyouapp.backend.domain.secondbrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.category.Category;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;
import beyou.beyouapp.backend.domain.secondbrain.SnapshotWindow.Thing;
import beyou.beyouapp.backend.domain.secondbrain.SnapshotWindow.Was;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainPatternDTO;

/**
 * Each pattern rule at its threshold: one history that just misses it and one that just meets
 * it. The thresholds are judgement calls and will move; these tests are what says which number
 * moved and what it now lets through.
 *
 * <p>Where a history is expected to show nothing, the assertion is on the whole list. A rule
 * that starts matching by accident is as much a regression as one that stops.
 */
class SecondBrainPatternsTest {

    /** A Monday. The eight weeks run from here; weeks 0 to 3 are the earlier half, 4 to 7 the later. */
    private static final LocalDate FIRST = LocalDate.of(2026, 9, 28);

    private final SnapshotWindow window = new SnapshotWindow();
    private final Thing gym = Thing.habit("Gym");

    private static LocalDate week(int index) {
        return FIRST.plusWeeks(index);
    }

    private static LocalDate day(int week, DayOfWeek weekday) {
        return week(week).plusDays(weekday.getValue() - 1L);
    }

    private List<SecondBrainPatternDTO> find() {
        return find(Map.of());
    }

    private List<SecondBrainPatternDTO> find(Map<LocalDate, Integer> moods) {
        return SecondBrainPatterns.find(window.snapshots(), FIRST, moods, window.live());
    }

    private SecondBrainPatternDTO gymPattern(SecondBrainPatternKind kind, Integer weekday, Integer asked,
            Integer missed, Integer skipped, Integer fromPercent, Integer toPercent, Integer weeks) {
        return new SecondBrainPatternDTO(kind, SecondBrainPatternSubjectType.HABIT, gym.id(), "Gym",
                weekday, asked, missed, skipped, fromPercent, toPercent, weeks);
    }

    /** The item came up on that weekday in each of the given weeks. */
    private void weekly(Thing thing, DayOfWeek weekday, Was was, int... weeks) {
        for (int week : weeks) {
            window.on(day(week, weekday), thing, was);
        }
    }

    @Test
    void theWindowStartsOnAMonday() {
        assertThat(FIRST.getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
        assertThat(find()).as("no history, no pattern").isEmpty();
    }

    // ---- WEEKDAY_MISS ----

    @Test
    @DisplayName("WEEKDAY_MISS: three Mondays, all three missed, three other days done")
    void weekdayMissAtItsThresholds() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.LEFT, 0, 1, 2);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1, 2);

        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.WEEKDAY_MISS, 1, 3, 3, null, null, null, null));
    }

    @Test
    @DisplayName("WEEKDAY_MISS: a habit skipped every Monday is missed on Mondays")
    void aSkipIsAMissOnAWeekday() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.SKIPPED, 0, 1, 2);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1, 2);

        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.WEEKDAY_MISS, 1, 3, 3, null, null, null, null));
    }

    @Test
    @DisplayName("WEEKDAY_MISS: two Mondays are not enough, however bad")
    void weekdayMissNeedsThreeTimesOnTheWeekday() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.LEFT, 0, 1);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1, 2);

        assertThat(find()).isEmpty();
    }

    @Test
    @DisplayName("WEEKDAY_MISS: two misses out of three Mondays is a bad fortnight, not a pattern")
    void weekdayMissNeedsThreeMisses() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.LEFT, 0, 1);
        weekly(gym, DayOfWeek.MONDAY, Was.DONE, 2);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1, 2);

        assertThat(find()).as("67% of Mondays, over the share, but only two misses").isEmpty();
    }

    @Test
    @DisplayName("WEEKDAY_MISS: three misses in five Mondays is 60% and counts, three in six is 50% and does not")
    void weekdayMissNeedsSixtyPercentOfTheWeekday() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.LEFT, 0, 1, 2);
        weekly(gym, DayOfWeek.MONDAY, Was.DONE, 3, 4);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1, 2);
        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.WEEKDAY_MISS, 1, 5, 3, null, null, null, null));

        weekly(gym, DayOfWeek.MONDAY, Was.DONE, 5);
        assertThat(find()).isEmpty();
    }

    @Test
    @DisplayName("WEEKDAY_MISS: with two other days there is nothing to compare Mondays with")
    void weekdayMissNeedsThreeTimesOnOtherDays() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.LEFT, 0, 1, 2);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1);

        assertThat(find()).isEmpty();
    }

    @Test
    @DisplayName("WEEKDAY_MISS: the other days may go half as badly at most; a habit missed everywhere has no weekday")
    void weekdayMissNeedsTheOtherDaysToGoBetter() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.LEFT, 0, 1, 2, 3);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.LEFT, 0, 1);
        weekly(gym, DayOfWeek.WEDNESDAY, Was.DONE, 2, 3);
        assertThat(find()).as("Mondays 100% missed, the other days 50%: exactly half").containsExactly(
                gymPattern(SecondBrainPatternKind.WEEKDAY_MISS, 1, 4, 4, null, null, null, null));

        // One more Wednesday missed in place of a done one: 75% on the other days.
        SnapshotWindow worse = new SnapshotWindow().alive(gym);
        for (int week = 0; week < 4; week++) {
            worse.on(day(week, DayOfWeek.MONDAY), gym, Was.LEFT);
            worse.on(day(week, DayOfWeek.WEDNESDAY), gym, week < 3 ? Was.LEFT : Was.DONE);
        }
        assertThat(SecondBrainPatterns.find(worse.snapshots(), FIRST, Map.of(), worse.live())).isEmpty();
    }

    // ---- FALLING and RISING ----

    @Test
    @DisplayName("FALLING: four times in each half and 25 points down")
    void fallingAtItsThresholds() {
        window.alive(gym).run(week(0), gym, 4, 0, 0).run(week(4), gym, 3, 1, 0);

        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.FALLING, null, null, null, null, 100, 75, null));
    }

    @Test
    @DisplayName("FALLING: 24 points down is not a fall")
    void fallingNeedsTwentyFivePoints() {
        // 25 of 25 in the earlier half, 19 of 25 in the later: 100% to 76%.
        window.alive(gym).run(week(0), gym, 25, 0, 0).run(week(4), gym, 19, 6, 0);

        assertThat(find()).isEmpty();
    }

    @Test
    @DisplayName("FALLING: a skip is not one of the four times a half needs")
    void fallingNeedsFourAnsweredTimesInEachHalf() {
        window.alive(gym).run(week(0), gym, 3, 0, 1).run(week(4), gym, 0, 4, 0);
        assertThat(find()).as("three answered and a skip, then nothing done").isEmpty();

        window.on(day(1, DayOfWeek.MONDAY), gym, Was.DONE);
        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.FALLING, null, null, null, null, 100, 0, null));
    }

    @Test
    @DisplayName("RISING: 25 points up counts, 20 does not")
    void risingAtItsThreshold() {
        window.alive(gym).run(week(0), gym, 3, 1, 0).run(week(4), gym, 4, 0, 0);
        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.RISING, null, null, null, null, 75, 100, null));

        SnapshotWindow less = new SnapshotWindow().alive(gym).run(week(0), gym, 4, 1, 0).run(week(4), gym, 5, 0, 0);
        assertThat(SecondBrainPatterns.find(less.snapshots(), FIRST, Map.of(), less.live()))
                .as("80% to 100%").isEmpty();
    }

    // ---- OFTEN_SKIPPED ----

    @Test
    @DisplayName("OFTEN_SKIPPED: three skips in five times is 60% and counts, four in seven is 57% and does not")
    void oftenSkippedNeedsSixtyPercent() {
        window.alive(gym).run(week(5), gym, 2, 0, 3);
        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.OFTEN_SKIPPED, null, 5, null, 3, null, null, null));

        SnapshotWindow less = new SnapshotWindow().alive(gym).run(week(5), gym, 3, 0, 4);
        assertThat(SecondBrainPatterns.find(less.snapshots(), FIRST, Map.of(), less.live())).isEmpty();
    }

    @Test
    @DisplayName("OFTEN_SKIPPED: three times are not enough, four are, and only the later half is read")
    void oftenSkippedNeedsFourTimesInTheLaterHalf() {
        window.alive(gym).run(week(5), gym, 0, 0, 3);
        assertThat(find()).as("skipped all three times it came up").isEmpty();

        window.on(day(6, DayOfWeek.MONDAY), gym, Was.DONE);
        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.OFTEN_SKIPPED, null, 4, null, 3, null, null, null));

        SnapshotWindow earlier = new SnapshotWindow().alive(gym).run(week(1), gym, 0, 0, 4);
        assertThat(SecondBrainPatterns.find(earlier.snapshots(), FIRST, Map.of(), earlier.live()))
                .as("four skips, all in the earlier half").isEmpty();
    }

    // ---- LONG_STEADY ----

    @Test
    @DisplayName("LONG_STEADY: every time done for the last four weeks, eight times")
    void longSteadyAtItsThresholds() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.DONE, 4, 5, 6, 7);
        weekly(gym, DayOfWeek.TUESDAY, Was.DONE, 4, 5, 6, 7);

        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.LONG_STEADY, null, null, null, null, null, null, 4));
    }

    @Test
    @DisplayName("LONG_STEADY: three weeks are not a run, and neither are seven times")
    void longSteadyNeedsFourWeeksAndEightTimes() {
        window.alive(gym);
        for (int week = 5; week <= 7; week++) {
            window.run(week(week), gym, 3, 0, 0);
        }
        assertThat(find()).as("nine times over three weeks").isEmpty();

        SnapshotWindow seven = new SnapshotWindow().alive(gym);
        for (int week = 4; week <= 7; week++) {
            seven.run(week(week), gym, week == 7 ? 1 : 2, 0, 0);
        }
        assertThat(SecondBrainPatterns.find(seven.snapshots(), FIRST, Map.of(), seven.live()))
                .as("four weeks, seven times").isEmpty();
    }

    @Test
    @DisplayName("LONG_STEADY: a skip, a week it never came up, or a last week without it ends the run")
    void longSteadyIsAnUnbrokenRunToTheLastClosedWeek() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.DONE, 4, 5, 6, 7);
        weekly(gym, DayOfWeek.TUESDAY, Was.DONE, 4, 5, 7);
        window.on(day(6, DayOfWeek.TUESDAY), gym, Was.SKIPPED);
        assertThat(find()).as("one skip two weeks ago").isEmpty();

        SnapshotWindow gap = new SnapshotWindow().alive(gym);
        for (int week : new int[] {3, 5, 6, 7}) {
            gap.run(week(week), gym, 2, 0, 0);
        }
        assertThat(SecondBrainPatterns.find(gap.snapshots(), FIRST, Map.of(), gap.live()))
                .as("week 4 never asked for it").isEmpty();

        SnapshotWindow stopped = new SnapshotWindow().alive(gym);
        for (int week = 3; week <= 6; week++) {
            stopped.run(week(week), gym, 2, 0, 0);
        }
        assertThat(SecondBrainPatterns.find(stopped.snapshots(), FIRST, Map.of(), stopped.live()))
                .as("four clean weeks that ended a week ago").isEmpty();
    }

    @Test
    @DisplayName("LONG_STEADY: once a week for all eight weeks is a run of eight")
    void longSteadyCountsTheWholeWindow() {
        window.alive(gym);
        weekly(gym, DayOfWeek.MONDAY, Was.DONE, 0, 1, 2, 3, 4, 5, 6, 7);

        assertThat(find()).containsExactly(
                gymPattern(SecondBrainPatternKind.LONG_STEADY, null, null, null, null, null, null, 8));
    }

    // ---- AREA_FALLING and AREA_RISING ----

    @Test
    @DisplayName("AREA_FALLING: eight times in each half and 20 points down")
    void areaFallingAtItsThresholds() {
        Category health = SnapshotWindow.category("Health");
        // 8 of 8, then 8 of 10. The habit itself moved 20 points, which is under its own 25.
        window.alive(gym, health).run(week(0), gym, 8, 0, 0).run(week(4), gym, 8, 2, 0);

        assertThat(find()).containsExactly(new SecondBrainPatternDTO(SecondBrainPatternKind.AREA_FALLING,
                SecondBrainPatternSubjectType.CATEGORY, health.getId(), "Health",
                null, null, null, null, 100, 80, null));
    }

    @Test
    @DisplayName("AREA_FALLING: 19 points is not enough, and neither are seven times in a half")
    void areaFallingNeedsTwentyPointsAndEightTimes() {
        Category health = SnapshotWindow.category("Health");
        // 8 of 8, then 17 of 21: 100% to 81%.
        window.alive(gym, health).run(week(0), gym, 8, 0, 0).run(week(4), gym, 17, 4, 0);
        assertThat(find()).isEmpty();

        // 7 of 7, then 4 of 8. The habit fell by its own rule; the area has too little to say so.
        SnapshotWindow few = new SnapshotWindow().alive(gym, health).run(week(0), gym, 7, 0, 0).run(week(4), gym, 4, 4, 0);
        assertThat(SecondBrainPatterns.find(few.snapshots(), FIRST, Map.of(), few.live()))
                .extracting(SecondBrainPatternDTO::kind).containsExactly(SecondBrainPatternKind.FALLING);
    }

    @Test
    @DisplayName("AREA_RISING: an area coming back is named after the habit that rose, and a deleted habit counts under no area")
    void areaRising() {
        Category health = SnapshotWindow.category("Health");
        window.alive(gym, health).run(week(0), gym, 4, 4, 0).run(week(4), gym, 8, 0, 0);
        assertThat(find()).extracting(SecondBrainPatternDTO::kind, SecondBrainPatternDTO::name,
                        SecondBrainPatternDTO::fromPercent, SecondBrainPatternDTO::toPercent)
                .containsExactly(
                        tuple(SecondBrainPatternKind.RISING, "Gym", 50, 100),
                        tuple(SecondBrainPatternKind.AREA_RISING, "Health", 50, 100));

        // The same history for a habit that no longer exists: it has no category left.
        SnapshotWindow gone = new SnapshotWindow().run(week(0), gym, 4, 4, 0).run(week(4), gym, 8, 0, 0);
        assertThat(SecondBrainPatterns.find(gone.snapshots(), FIRST, Map.of(), gone.live()))
                .extracting(SecondBrainPatternDTO::kind).containsExactly(SecondBrainPatternKind.RISING);
    }

    // ---- MOOD_LINK ----

    /** Six days of week 2: three low-mood days first, then three good ones. */
    private Map<LocalDate, Integer> moods(int low, int good) {
        Map<LocalDate, Integer> moods = new HashMap<>();
        for (int i = 0; i < 3; i++) {
            moods.put(week(2).plusDays(i), low);
            moods.put(week(2).plusDays(3 + i), good);
        }
        return moods;
    }

    @Test
    @DisplayName("MOOD_LINK: three days at level 2, three at level 4, and the routine 20 points apart")
    void moodLinkAtItsThresholds() {
        Thing read = Thing.habit("Read");
        // Low days: 4 of 5. Good days: 3 of 3.
        window.alive(gym).alive(read).run(week(2), gym, 6, 0, 0)
                .on(week(2), read, Was.DONE).on(week(2).plusDays(1), read, Was.LEFT);

        assertThat(find(moods(2, 4))).containsExactly(new SecondBrainPatternDTO(SecondBrainPatternKind.MOOD_LINK,
                null, null, null, null, null, null, null, 80, 100, null));
        assertThat(find()).as("MOOD is off: the levels were not read, so there is nothing to link").isEmpty();
        assertThat(find(moods(3, 4))).as("level 3 is neither low nor good").isEmpty();
        assertThat(find(moods(2, 3))).isEmpty();
    }

    @Test
    @DisplayName("MOOD_LINK: 17 points apart is not a link")
    void moodLinkNeedsTwentyPoints() {
        Thing read = Thing.habit("Read");
        // Low days: 5 of 6. Good days: 3 of 3.
        window.alive(gym).alive(read).run(week(2), gym, 6, 0, 0)
                .on(week(2), read, Was.DONE).on(week(2).plusDays(1), read, Was.LEFT)
                .on(week(2).plusDays(2), read, Was.DONE);

        assertThat(find(moods(2, 4))).isEmpty();
    }

    @Test
    @DisplayName("MOOD_LINK: a low day with everything skipped asked nothing, so two low days are left and that is too few")
    void moodLinkNeedsThreeDaysWithSomethingAsked() {
        window.alive(gym)
                .on(week(2), gym, Was.LEFT).on(week(2).plusDays(1), gym, Was.LEFT)
                .on(week(2).plusDays(2), gym, Was.SKIPPED)
                .run(week(2).plusDays(3), gym, 3, 0, 0);

        assertThat(find(moods(1, 5))).isEmpty();

        // The third low day answered after all: 0% against 100%.
        SnapshotWindow three = new SnapshotWindow().alive(gym).run(week(2), gym, 0, 3, 0)
                .run(week(2).plusDays(3), gym, 3, 0, 0);
        assertThat(SecondBrainPatterns.find(three.snapshots(), FIRST, moods(1, 5), three.live()))
                .extracting(SecondBrainPatternDTO::kind, SecondBrainPatternDTO::fromPercent,
                        SecondBrainPatternDTO::toPercent)
                .contains(tuple(SecondBrainPatternKind.MOOD_LINK, 0, 100));
    }

    // ---- one pattern per item, and the order on the page ----

    @Test
    @DisplayName("an item gets one pattern: WEEKDAY_MISS before FALLING before OFTEN_SKIPPED before RISING before LONG_STEADY")
    void onePatternPerItemInAFixedOrder() {
        // Missed every Monday of the later half, which is also a fall from 100% to 50%.
        SnapshotWindow mondays = new SnapshotWindow().alive(gym);
        for (int week = 0; week < 8; week++) {
            mondays.on(day(week, DayOfWeek.WEDNESDAY), gym, Was.DONE);
            if (week >= 4) {
                mondays.on(day(week, DayOfWeek.MONDAY), gym, Was.LEFT);
            }
        }
        assertThat(SecondBrainPatterns.find(mondays.snapshots(), FIRST, Map.of(), mondays.live()))
                .extracting(SecondBrainPatternDTO::kind).containsExactly(SecondBrainPatternKind.WEEKDAY_MISS);

        // Fell to nothing, and was skipped six times in ten.
        SnapshotWindow fell = new SnapshotWindow().alive(gym)
                .run(week(0), gym, 4, 0, 0).run(week(4), gym, 0, 4, 0).run(week(5), gym, 0, 0, 6);
        assertThat(SecondBrainPatterns.find(fell.snapshots(), FIRST, Map.of(), fell.live()))
                .extracting(SecondBrainPatternDTO::kind).containsExactly(SecondBrainPatternKind.FALLING);

        // Rose from 50% to 100% of what was answered, and was skipped six times in ten.
        SnapshotWindow skipped = new SnapshotWindow().alive(gym)
                .run(week(0), gym, 2, 2, 0).run(week(4), gym, 4, 0, 0).run(week(5), gym, 0, 0, 6);
        assertThat(SecondBrainPatterns.find(skipped.snapshots(), FIRST, Map.of(), skipped.live()))
                .extracting(SecondBrainPatternDTO::kind).containsExactly(SecondBrainPatternKind.OFTEN_SKIPPED);

        // Rose from 50%, and has been done every time for four weeks.
        SnapshotWindow rose = new SnapshotWindow().alive(gym).run(week(0), gym, 2, 2, 0);
        for (int week = 4; week <= 7; week++) {
            rose.run(week(week), gym, 2, 0, 0);
        }
        assertThat(SecondBrainPatterns.find(rose.snapshots(), FIRST, Map.of(), rose.live()))
                .extracting(SecondBrainPatternDTO::kind).containsExactly(SecondBrainPatternKind.RISING);
    }

    @Test
    @DisplayName("at most six, the worrying kinds first, and the strongest first inside a kind")
    void orderedByKindThenStrengthAndCutAtSix() {
        Thing mondays = Thing.habit("Mondays");
        Thing collapsed = Thing.habit("Collapsed");
        Thing dipped = Thing.habit("Dipped");
        Thing skipped = Thing.habit("Skipped");
        Thing rose = Thing.habit("Rose");
        Thing fourWeeks = Thing.habit("Four weeks");
        Thing eightWeeks = Thing.habit("Eight weeks");
        for (Thing thing : List.of(mondays, collapsed, dipped, skipped, rose, fourWeeks, eightWeeks)) {
            window.alive(thing);
        }
        // Written in an order that is not the one expected back.
        weekly(fourWeeks, DayOfWeek.MONDAY, Was.DONE, 4, 5, 6, 7);
        weekly(fourWeeks, DayOfWeek.TUESDAY, Was.DONE, 4, 5, 6, 7);
        weekly(eightWeeks, DayOfWeek.MONDAY, Was.DONE, 0, 1, 2, 3, 4, 5, 6, 7);
        window.run(week(0), rose, 3, 1, 0).run(week(4), rose, 4, 0, 0);
        window.run(week(5), skipped, 1, 0, 3);
        window.run(week(0), dipped, 4, 0, 0).run(week(4), dipped, 3, 1, 0);
        window.run(week(0), collapsed, 4, 0, 0).run(week(4), collapsed, 0, 4, 0);
        weekly(mondays, DayOfWeek.MONDAY, Was.LEFT, 0, 1, 2);
        weekly(mondays, DayOfWeek.WEDNESDAY, Was.DONE, 0, 1, 2);

        assertThat(find()).extracting(SecondBrainPatternDTO::kind, SecondBrainPatternDTO::name).containsExactly(
                tuple(SecondBrainPatternKind.WEEKDAY_MISS, "Mondays"),
                tuple(SecondBrainPatternKind.FALLING, "Collapsed"),
                tuple(SecondBrainPatternKind.FALLING, "Dipped"),
                tuple(SecondBrainPatternKind.OFTEN_SKIPPED, "Skipped"),
                tuple(SecondBrainPatternKind.RISING, "Rose"),
                tuple(SecondBrainPatternKind.LONG_STEADY, "Eight weeks"));
        assertThat(SecondBrainPatternKind.values()).as("the declaration order is the order on the page").containsExactly(
                SecondBrainPatternKind.WEEKDAY_MISS, SecondBrainPatternKind.FALLING,
                SecondBrainPatternKind.OFTEN_SKIPPED, SecondBrainPatternKind.AREA_FALLING,
                SecondBrainPatternKind.MOOD_LINK, SecondBrainPatternKind.RISING,
                SecondBrainPatternKind.AREA_RISING, SecondBrainPatternKind.LONG_STEADY);
    }

    // ---- what a pattern is called ----

    @Test
    @DisplayName("a thing that still exists carries its id and today's name; a deleted one its last name and no id")
    void namesAndIds() {
        Thing renamed = new Thing(SnapshotItemType.HABIT, gym.id(), "Gym at dawn");
        Thing inbox = Thing.task("Clear the inbox");
        Thing oldName = Thing.habit("Jog");
        Thing lastName = new Thing(SnapshotItemType.HABIT, oldName.id(), "Run");
        window.alive(gym, "Gym, evenings").alive(inbox)
                .run(week(0), gym, 2, 0, 0).run(week(0).plusDays(2), renamed, 2, 0, 0).run(week(4), renamed, 0, 4, 0)
                .run(week(0), inbox, 4, 0, 0).run(week(4), inbox, 0, 4, 0)
                .run(week(0), oldName, 4, 0, 0).run(week(4), lastName, 0, 4, 0);

        assertThat(find()).extracting(SecondBrainPatternDTO::subjectType, SecondBrainPatternDTO::subjectId,
                        SecondBrainPatternDTO::name)
                .containsExactly(
                        tuple(SecondBrainPatternSubjectType.TASK, inbox.id(), "Clear the inbox"),
                        tuple(SecondBrainPatternSubjectType.HABIT, gym.id(), "Gym, evenings"),
                        tuple(SecondBrainPatternSubjectType.HABIT, null, "Run"));
    }
}
