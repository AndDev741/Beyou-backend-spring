package beyou.beyouapp.backend.integration.secondbrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import beyou.beyouapp.backend.domain.briefing.dto.BriefingSecondBrain;
import beyou.beyouapp.backend.domain.category.Category;
import beyou.beyouapp.backend.domain.category.CategoryRepository;
import beyou.beyouapp.backend.domain.common.XpProgress;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.goal.GoalRepository;
import beyou.beyouapp.backend.domain.goal.GoalStatus;
import beyou.beyouapp.backend.domain.goal.GoalTerm;
import beyou.beyouapp.backend.domain.habit.Habit;
import beyou.beyouapp.backend.domain.habit.HabitRepository;
import beyou.beyouapp.backend.domain.mood.MoodService;
import beyou.beyouapp.backend.domain.mood.dto.UpsertMoodEntryDTO;
import beyou.beyouapp.backend.domain.routine.itemGroup.HabitGroup;
import beyou.beyouapp.backend.domain.routine.schedule.Schedule;
import beyou.beyouapp.backend.domain.routine.schedule.ScheduleRepository;
import beyou.beyouapp.backend.domain.routine.schedule.WeekDay;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshotRepository;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotCheck;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;
import beyou.beyouapp.backend.domain.routine.snapshot.XpDecayStrategy;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.DiaryRoutine;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.DiaryRoutineRepository;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.RoutineSection;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainDriftKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainFactKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainQuestion;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainQuestionKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainQuestionStatus;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSignals;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSource;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainStore;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSubjectType;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeeklyReview;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAnswerRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAnswerResultDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainNoteDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOverviewDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainQuestionDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeekPointDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Area;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Day;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalBehind;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalDone;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalMoved;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Item;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Mood;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.notification.preferences.NotificationPreferencesService;
import beyou.beyouapp.backend.notification.preferences.dto.UpdateNotificationPreferencesDTO;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

/**
 * Second Brain step 3 against a real Postgres, with no model: the weekly review and where it is
 * stored, what the page answers about eight weeks, when a drift question is asked, what a
 * waiting question waits for, and what the morning dialog and the assistant are handed.
 *
 * <p>The thresholds of the patterns and of drift are {@code SecondBrainPatternsTest} and
 * {@code SecondBrainDriftTest}; here they are only crossed, to see what is built on them. What
 * a model adds, and the proof that none is called inside a transaction, is in
 * {@link SecondBrainModelCallIT}. The daily pass and its mails are in {@code SecondBrainCoachIT}.
 *
 * <p>Transactional, so every case runs in one transaction and rolls back.
 */
@Transactional
class SecondBrainCoachingIT extends AbstractIntegrationTest {

    /** A Wednesday at noon UTC. The last closed week is the 16th to the 22nd of November. */
    private static final Instant NOW = Instant.parse("2026-11-25T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    private static final LocalDate YESTERDAY = TODAY.minusDays(1);
    private static final LocalDate WEEK = LocalDate.of(2026, 11, 16);
    private static final LocalDate WEEK_BEFORE = WEEK.minusWeeks(1);
    /** What a stored review holds when nothing happened, written the way the server writes it. */
    private static final String EMPTY_FACTS =
            "{\"routine\":null,\"goals\":null,\"areas\":[],\"mood\":null,\"steadyCount\":0,\"goalValues\":null}";

    private enum Was { DONE, LEFT, SKIPPED }

    @Autowired private SecondBrainService service;
    @Autowired private SecondBrainStore store;
    @Autowired private SecondBrainSignals signals;
    @Autowired private NotificationPreferencesService preferencesService;
    @Autowired private UserRepository userRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private HabitRepository habitRepository;
    @Autowired private GoalRepository goalRepository;
    @Autowired private ScheduleRepository scheduleRepository;
    @Autowired private DiaryRoutineRepository diaryRoutineRepository;
    @Autowired private RoutineSnapshotRepository snapshotRepository;
    @Autowired private MoodService moodService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private User owner;
    private User stranger;
    private History history;

    @BeforeEach
    void seed() {
        owner = newUser("coach-owner", "en");
        stranger = newUser("coach-stranger", "en");
        history = new History(owner);
        setClock(NOW);
    }

    // ---- the weekly review ----

    @Test
    @DisplayName("the review of a closed week: its numbers against the week before, day by day, by item, by area, by goal and by mood")
    void theReviewOfASeededFortnight() {
        Fortnight seeded = seedFortnight();
        assertThat(service.overview(owner).reviewDue()).as("the week closed and nobody wrote its review").isTrue();
        assertThat(service.overview(owner).review()).isNull();

        SecondBrainWeeklyReviewDTO review = service.writeReview(owner).orElseThrow();

        assertThat(review.id()).isNotNull();
        assertThat(review.weekStart()).isEqualTo(WEEK);
        assertThat(review.weekEnd()).isEqualTo(WEEK.plusDays(6));
        assertThat(review.routine().asked()).isEqualTo(16);
        assertThat(review.routine().checked()).isEqualTo(12);
        assertThat(review.routine().skipped()).isEqualTo(1);
        assertThat(review.routine().percent()).as("12 of the 15 that were not skipped").isEqualTo(80);
        assertThat(review.routine().previousPercent()).as("8 of 11 the week before").isEqualTo(73);
        assertThat(review.routine().days()).as("exactly seven, Monday first, zeros for a day with no routine")
                .containsExactly(
                        new Day(WEEK, 3, 3, 0),
                        new Day(WEEK.plusDays(1), 3, 2, 0),
                        new Day(WEEK.plusDays(2), 3, 2, 0),
                        new Day(WEEK.plusDays(3), 3, 2, 1),
                        new Day(WEEK.plusDays(4), 3, 2, 0),
                        new Day(WEEK.plusDays(5), 1, 1, 0),
                        new Day(WEEK.plusDays(6), 0, 0, 0));
        assertThat(review.routine().slipping()).containsExactly(new Item("Gym", 5, 1, 1));
        assertThat(review.routine().steady()).containsExactly(new Item("Meditate", 5, 5, 0), new Item("Read", 5, 5, 0));
        assertThat(review.routine().recovered()).as("slipping the week before, kept in this one")
                .containsExactly("Meditate");
        assertThat(review.routine().newlySlipping()).containsExactly("Gym");
        assertThat(review.areas()).as("one week against the week before, the worst first").containsExactly(
                new Area(seeded.health().getId(), "Health", "icon", 40, 100),
                new Area(seeded.mind().getId(), "Mind", "icon", 100, 57));
        assertThat(review.mood()).as("levels only").isEqualTo(new Mood(4.0, 2.5, 3));
        assertThat(review.goals().completed()).as("completed inside the week, not before it and not after")
                .containsExactly(new GoalDone("Run 5k"));
        assertThat(review.goals().moved()).as("a first review has nothing to compare with").isEmpty();
        assertThat(review.goals().behind()).containsExactly(new GoalBehind("Save 5000", 5));
        assertThat(review.text()).as("no model in the test profile").isNull();
        assertThat(review.intention()).isNull();
        assertThat(review.previousIntention()).isNull();
        assertThat(review.seenAt()).isNull();
        assertThat(review.createdAt()).isEqualTo(NOW);

        // What the row keeps beyond the wire: how many were steady, and each open goal's value.
        String facts = jdbc.queryForObject("SELECT facts FROM second_brain_weekly_reviews WHERE id = ?",
                String.class, review.id());
        assertThat(facts).contains("\"steadyCount\":2").contains("\"" + seeded.saving().getId() + "\":4.0");

        // The page shows it, stops asking for it, and draws the eight weeks it sits at the end of.
        entityManager.flush();
        entityManager.clear();
        SecondBrainOverviewDTO page = service.overview(owner);
        assertThat(page.review()).isEqualTo(review);
        assertThat(page.reviewDue()).isFalse();
        assertThat(page.weeks()).hasSize(8);
        assertThat(page.weeks().get(0)).isEqualTo(new SecondBrainWeekPointDTO(WEEK.minusWeeks(7), null));
        assertThat(page.weeks().subList(6, 8)).containsExactly(
                new SecondBrainWeekPointDTO(WEEK_BEFORE, 73), new SecondBrainWeekPointDTO(WEEK, 80));
    }

    @Test
    @DisplayName("writing twice keeps one row, and a check made later does not rewrite a week already closed")
    void aReviewIsWrittenOnce() {
        seedFortnight();
        SecondBrainWeeklyReviewDTO first = service.writeReview(owner).orElseThrow();

        // Sunday of that week is checked after the fact.
        Habit late = habit(owner, "Late");
        history.on(WEEK.plusDays(6), late, Was.DONE).save();
        SecondBrainWeeklyReviewDTO second = service.writeReview(owner).orElseThrow();

        assertThat(second).isEqualTo(first);
        assertThat(second.routine().asked()).isEqualTo(16);
        assertThat(rows("second_brain_weekly_reviews", owner)).isEqualTo(1);
        assertThat(service.overview(owner).weeks().get(7).percent())
                .as("the line of weeks is live, so it does count the late check: 13 of 16").isEqualTo(81);
    }

    @Test
    @DisplayName("a week with nothing asked, nothing completed and nothing moved gets no review")
    void anEmptyWeekHasNothingToSay() {
        assertThat(service.writeReview(owner)).isEmpty();

        // A mood and a goal standing still are not a week worth closing either.
        moodService.upsert(owner, WEEK, new UpsertMoodEntryDTO(4, null));
        goal(owner, "Save 5000", 4d, 10d, TODAY.plusDays(5));
        entityManager.flush();
        entityManager.clear();

        assertThat(service.writeReview(owner)).isEmpty();
        assertThat(rows("second_brain_weekly_reviews", owner)).isZero();
        SecondBrainOverviewDTO page = service.overview(owner);
        assertThat(page.reviewDue()).isFalse();
        assertThat(page.review()).isNull();
        assertThat(service.reviews(owner, 12)).isEmpty();
    }

    @Test
    @DisplayName("a goal has moved when its value differs from what the previous review kept, and each review hands its intention to the next")
    void movedGoalsAndIntentionsAcrossTwoReviews() {
        Goal books = goal(owner, "Read 12 books", 3d, 12d, TODAY.plusDays(60));
        goal(owner, "Save 5000", 200d, 5000d, TODAY.plusDays(60));
        completedGoal(owner, "Run 5k", WEEK.plusDays(2));
        entityManager.flush();
        entityManager.clear();

        SecondBrainWeeklyReviewDTO first = service.writeReview(owner).orElseThrow();
        assertThat(first.goals().moved()).isEmpty();
        assertThat(service.setReviewIntention(owner, first.id(), "  Train on Tuesday instead  ").intention())
                .isEqualTo("Train on Tuesday instead");
        assertThat(service.intentionForChat(owner))
                .isEqualTo("- What the user said they want from this week: \"Train on Tuesday instead\"");

        // The week after: one goal moved, one stood still, one is new and has nothing kept.
        Goal moved = goalRepository.findById(books.getId()).orElseThrow();
        moved.setCurrentValue(5d);
        goalRepository.saveAndFlush(moved);
        goal(owner, "Learn to swim", 1d, 20d, TODAY.plusDays(60));
        entityManager.flush();
        entityManager.clear();
        setClock(NOW.plus(Duration.ofDays(7)));
        assertThat(service.overview(owner).reviewDue()).as("a moved goal is something to say").isTrue();
        assertThat(service.intentionForChat(owner)).as("that intention was for the week that just closed").isEmpty();

        SecondBrainWeeklyReviewDTO second = service.writeReview(owner).orElseThrow();
        assertThat(second.weekStart()).isEqualTo(WEEK.plusWeeks(1));
        assertThat(second.routine()).as("nothing was asked that week").isNull();
        assertThat(second.goals().moved()).containsExactly(new GoalMoved("Read 12 books", "books", 3d, 5d, 12d));
        assertThat(second.goals().completed()).isEmpty();
        assertThat(second.previousIntention()).isEqualTo("Train on Tuesday instead");
        assertThat(second.intention()).isNull();

        // Newest first, each with the intention of the week before it.
        List<SecondBrainWeeklyReviewDTO> listed = service.reviews(owner, 12);
        assertThat(listed).extracting(SecondBrainWeeklyReviewDTO::id).containsExactly(second.id(), first.id());
        assertThat(listed.get(0).previousIntention()).isEqualTo("Train on Tuesday instead");
        assertThat(listed.get(1).previousIntention()).isNull();
        assertThat(service.reviews(owner, 1)).as("the limit cuts the list, not what the newest one knows")
                .containsExactly(second);
        assertThat(service.overview(owner).review()).isEqualTo(second);

        // An intention is for the week ahead, and the first review's week ahead is over.
        assertErrorKey(() -> service.setReviewIntention(owner, first.id(), "Too late"),
                ErrorKey.SECOND_BRAIN_REVIEW_CLOSED);
        assertThat(service.setReviewIntention(owner, second.id(), "Sleep before midnight").previousIntention())
                .isEqualTo("Train on Tuesday instead");

        // A third week in which nothing moved: no review, and the page keeps showing the newest one.
        setClock(NOW.plus(Duration.ofDays(14)));
        assertThat(service.writeReview(owner)).isEmpty();
        SecondBrainOverviewDTO page = service.overview(owner);
        assertThat(page.reviewDue()).isFalse();
        assertThat(page.review().id()).as("the newest stored review, whichever week it is").isEqualTo(second.id());
        assertThat(service.intentionForChat(owner)).as("no review for the week that just closed").isEmpty();

        // It is the newest review, and its week ahead is over all the same: an intention saved
        // on it now would be read as what the person wanted from a week that already ended.
        assertErrorKey(() -> service.setReviewIntention(owner, second.id(), "A week late"),
                ErrorKey.SECOND_BRAIN_REVIEW_CLOSED);
        assertThat(service.reviews(owner, 1).get(0).intention()).isEqualTo("Sleep before midnight");
    }

    @Test
    @DisplayName("a review written with GOALS off keeps no goal values, so the next one cannot say a goal moved")
    void movedNeedsAReviewThatKeptTheGoals() {
        Goal books = goal(owner, "Read 12 books", 3d, 12d, TODAY.plusDays(60));
        seedFortnight();
        service.setSource(owner, SecondBrainSource.GOALS, false);
        SecondBrainWeeklyReviewDTO first = service.writeReview(owner).orElseThrow();
        assertThat(first.goals()).as("GOALS was off").isNull();
        assertThat(first.routine()).isNotNull();

        service.setSource(owner, SecondBrainSource.GOALS, true);
        Goal moved = goalRepository.findById(books.getId()).orElseThrow();
        moved.setCurrentValue(5d);
        goalRepository.saveAndFlush(moved);
        entityManager.clear();
        setClock(NOW.plus(Duration.ofDays(7)));

        SecondBrainWeeklyReviewDTO second = service.writeReview(owner).orElseThrow();
        assertThat(second.goals().completed()).containsExactly(new GoalDone("Done since"));
        assertThat(second.goals().moved()).as("3 to 5, and the review before it never kept the 3").isEmpty();
    }

    @Test
    @DisplayName("a review is marked seen once, and its intention is trimmed, cut to 200 and cleared by a blank")
    void seenOnceAndTheIntention() {
        completedGoal(owner, "Run 5k", WEEK.plusDays(2));
        SecondBrainWeeklyReviewDTO review = service.writeReview(owner).orElseThrow();

        setClock(NOW.plusSeconds(60));
        service.markReviewSeen(owner, review.id());
        setClock(NOW.plusSeconds(3600));
        service.markReviewSeen(owner, review.id());
        entityManager.clear();
        assertThat(service.reviews(owner, 12).get(0).seenAt()).as("the first time, not the latest")
                .isEqualTo(NOW.plusSeconds(60));

        assertThat(service.setReviewIntention(owner, review.id(), "x".repeat(300)).intention())
                .hasSize(SecondBrainWeeklyReview.INTENTION_MAX);
        assertThat(service.setReviewIntention(owner, review.id(), "   ").intention()).isNull();
        assertThat(service.setReviewIntention(owner, review.id(), null).intention()).isNull();
    }

    @Test
    @DisplayName("a review is its owner's: seen and intention on someone else's, or on none, are the same 404")
    void reviewsAreOwned() {
        completedGoal(owner, "Run 5k", WEEK.plusDays(2));
        SecondBrainWeeklyReviewDTO review = service.writeReview(owner).orElseThrow();

        assertErrorKey(() -> service.markReviewSeen(stranger, review.id()), ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND);
        assertErrorKey(() -> service.setReviewIntention(stranger, review.id(), "Mine now"),
                ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND);
        assertErrorKey(() -> service.markReviewSeen(owner, UUID.randomUUID()), ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND);
        assertErrorKey(() -> service.setReviewIntention(owner, UUID.randomUUID(), "x"),
                ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND);

        entityManager.clear();
        SecondBrainWeeklyReviewDTO untouched = service.reviews(owner, 12).get(0);
        assertThat(untouched.seenAt()).isNull();
        assertThat(untouched.intention()).isNull();
        assertThat(service.reviews(stranger, 12)).isEmpty();
        assertThat(service.overview(stranger).review()).isNull();
    }

    @Test
    @DisplayName("an account keeps its newest 52 reviews")
    void atMostFiftyTwoReviews() {
        for (int weeksBack = 1; weeksBack <= SecondBrainWeeklyReview.MAX_PER_USER; weeksBack++) {
            storedReview(owner, WEEK.minusWeeks(weeksBack));
        }
        completedGoal(owner, "Run 5k", WEEK.plusDays(2));

        service.writeReview(owner).orElseThrow();

        assertThat(rows("second_brain_weekly_reviews", owner)).isEqualTo(SecondBrainWeeklyReview.MAX_PER_USER);
        assertThat(jdbc.queryForObject("SELECT min(week_start) FROM second_brain_weekly_reviews WHERE user_id = ?",
                java.sql.Date.class, owner.getId()).toLocalDate())
                .as("the oldest went").isEqualTo(WEEK.minusWeeks(SecondBrainWeeklyReview.MAX_PER_USER - 1L));
        assertThat(service.reviews(owner, 52)).hasSize(52).first()
                .extracting(SecondBrainWeeklyReviewDTO::weekStart).isEqualTo(WEEK);
    }

    // ---- the switches ----

    @Test
    @DisplayName("a source that is off is not in the review, not on the page, and not read")
    void whatASwitchTurnsOff() {
        seedFortnight();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);

        statistics.clear();
        SecondBrainOverviewDTO everything = service.overview(owner);
        assertThat(everything.weeks()).hasSize(8);
        // The window is read once, in two narrow queries: the days, then the checks. Neither
        // loads a snapshot's structure, which is what made the joined read heavy.
        assertThat(executions(statistics, "SELECT rs.id, rs.snapshotDate"))
                .as("the days of the whole window, once: " + Arrays.toString(statistics.getQueries()))
                .isEqualTo(1);
        assertThat(executions(statistics, "FROM SnapshotCheck"))
                .as("the checks of the whole window, once").isEqualTo(1);
        assertThat(executions(statistics, "RoutineSnapshot"))
                .as("and no other snapshot read").isEqualTo(2);
        assertThat(executions(statistics, "MoodEntry")).isEqualTo(1);

        service.setSource(owner, SecondBrainSource.ROUTINES, false);
        service.setSource(owner, SecondBrainSource.MOOD, false);
        entityManager.flush();
        entityManager.clear();
        statistics.clear();
        SecondBrainOverviewDTO page = service.overview(owner);
        assertThat(page.routine()).isNull();
        assertThat(page.weeks()).isEmpty();
        assertThat(page.patterns()).isEmpty();
        assertThat(page.drift()).extracting(SecondBrainDriftItemDTO::kind)
                .as("goals are still on").containsExactly(SecondBrainDriftKind.GOAL_BEHIND);
        assertThat(executions(statistics, "RoutineSnapshot")).as("ROUTINES is off, so no snapshot is read").isZero();
        assertThat(executions(statistics, "MoodEntry")).as("MOOD is off, so no level is read").isZero();

        SecondBrainWeeklyReviewDTO review = service.writeReview(owner).orElseThrow();
        assertThat(review.routine()).isNull();
        assertThat(review.areas()).isEmpty();
        assertThat(review.mood()).isNull();
        assertThat(review.goals().completed()).as("the completed goal alone is something to say")
                .containsExactly(new GoalDone("Run 5k"));
    }

    @Test
    @DisplayName("the page carries the mail switch, off until the person turns it on")
    void emailAlertsFollowThePreference() {
        assertThat(service.overview(owner).emailAlerts()).isFalse();
        assertThat(rows("notification_preferences", owner)).as("reading the page writes no row").isZero();

        preferencesService.update(owner, new UpdateNotificationPreferencesDTO(null, null, null, null, true));
        entityManager.flush();

        assertThat(service.overview(owner).emailAlerts()).isTrue();
        assertThat(service.overview(stranger).emailAlerts()).isFalse();
    }

    // ---- patterns and drift on the page ----

    @Test
    @DisplayName("the page, the morning dialog and the assistant are handed the same patterns and the same drift")
    void patternsAndDriftReachEveryReader() {
        Habit gym = seedDrift();
        Habit read = habit(owner, "Read");
        // Read: missed on every Monday of the last eight weeks' first three, done on Wednesdays.
        for (int week = 7; week >= 5; week--) {
            history.on(WEEK.minusWeeks(week), read, Was.LEFT).on(WEEK.minusWeeks(week).plusDays(2), read, Was.DONE);
        }
        history.save();

        SecondBrainOverviewDTO page = service.overview(owner);

        assertThat(page.patterns()).extracting(pattern -> pattern.kind().name(), pattern -> pattern.name(),
                        pattern -> pattern.weekday(), pattern -> pattern.asked(), pattern -> pattern.missed())
                .contains(tuple("WEEKDAY_MISS", "Read", 1, 3, 3));
        assertThat(page.drift()).containsExactly(
                new SecondBrainDriftItemDTO(SecondBrainDriftKind.HABIT_SLIPPING, SecondBrainSubjectType.HABIT,
                        gym.getId(), "Gym", 4, 2, null, null),
                new SecondBrainDriftItemDTO(SecondBrainDriftKind.GOAL_BEHIND, SecondBrainSubjectType.GOAL,
                        goalId(owner, "Save 5000"), "Save 5000", null, null, 5L, null));
        assertThat(signals.drift(owner, TODAY, store.enabledSources(owner.getId())))
                .as("the short read behind the dialog and the pass cuts the same list").isEqualTo(page.drift());

        String data = signals.promptData(owner, TODAY, store.enabledSources(owner.getId()), List.of(),
                "Train on Tuesday instead");
        assertThat(data).contains("PATTERNS (last eight weeks)\n", "DRIFT (what the person is moving away from right now)\n",
                "THIS WEEK'S INTENTION (what the person said they want from this week)\n- \"Train on Tuesday instead\"\n",
                "\"Read\"", "\"Gym\"", "\"Save 5000\"");
        assertThat(data).doesNotContain(TODAY.getYear() + "-").as("no ISO date for a model to copy");
        assertThat(signals.promptData(owner, TODAY, store.enabledSources(owner.getId()), List.of(), null))
                .as("no intention, no section").doesNotContain("INTENTION");
        assertThat(signals.promptData(owner, TODAY, Set.of(SecondBrainSource.MOOD), List.of(), null))
                .as("neither source behind them is on").doesNotContain("PATTERNS").doesNotContain("DRIFT");

        Map<String, Object> week = service.weekForAssistant(owner);
        assertThat(week).containsOnlyKeys("weeklyReview", "patterns", "drift");
        assertThat((List<String>) week.get("weeklyReview")).containsExactly(
                "No weekly review yet. The first one is written once a week has closed with something in it.");
        assertThat((List<String>) week.get("patterns")).anySatisfy(line -> assertThat(line).contains("\"Read\""));
        assertThat((List<String>) week.get("drift")).hasSize(2)
                .anySatisfy(line -> assertThat(line).contains("\"Gym\""));
        assertThat(service.weekForAssistant(stranger).get("drift")).isEqualTo(List.of("Nothing is drifting."));
    }

    @Test
    @DisplayName("the assistant reads the newest review with its numbers and both intentions")
    void theAssistantReadsTheNewestReview() {
        seedFortnight();
        SecondBrainWeeklyReviewDTO review = service.writeReview(owner).orElseThrow();
        service.setReviewIntention(owner, review.id(), "Train on Tuesday instead");
        entityManager.flush();
        entityManager.clear();

        List<String> lines = (List<String>) service.weekForAssistant(owner).get("weeklyReview");

        assertThat(lines.get(0)).isEqualTo("Week of 2026-11-16 to 2026-11-22.");
        assertThat(lines).anySatisfy(line -> assertThat(line).contains("\"Gym\"").startsWith("Slipping"));
        assertThat(lines).anySatisfy(line -> assertThat(line).contains("Goal completed in the week: \"Run 5k\"."));
        assertThat(lines).last().isEqualTo(
                "What the user wants from the week after it: \"Train on Tuesday instead\"");
    }

    // ---- the morning dialog ----

    @Test
    @DisplayName("the morning dialog gets the week of a review nobody opened, for seven days, and the drift list")
    void whatTheBriefingIsHanded() {
        Habit gym = seedDrift();
        history.save();
        assertThat(service.forBriefing(owner, TODAY)).as("the account never opened Second Brain").isNull();

        usesThePage(owner);
        BriefingSecondBrain drifting = service.forBriefing(owner, TODAY);
        assertThat(drifting.reviewWeekStart()).isNull();
        assertThat(drifting.drift()).isEqualTo(service.overview(owner).drift())
                .extracting(SecondBrainDriftItemDTO::subjectId).contains(gym.getId());
        assertThat(service.forBriefing(stranger, TODAY)).isNull();

        usesThePage(stranger);
        assertThat(service.forBriefing(stranger, TODAY)).as("uses the page, and has nothing to show").isNull();
        completedGoal(stranger, "Run 5k", WEEK.plusDays(2));
        SecondBrainWeeklyReviewDTO review = service.writeReview(stranger).orElseThrow();
        assertThat(service.forBriefing(stranger, TODAY)).isEqualTo(new BriefingSecondBrain(WEEK, List.of()));
        // The week ended on the 22nd. Seven days on it is still worth a line, eight days on it is not.
        assertThat(service.forBriefing(stranger, WEEK.plusDays(13)).reviewWeekStart()).isEqualTo(WEEK);
        assertThat(service.forBriefing(stranger, WEEK.plusDays(14))).isNull();

        service.markReviewSeen(stranger, review.id());
        entityManager.clear();
        assertThat(service.forBriefing(stranger, TODAY)).as("opened on the page, so the dialog lets it be").isNull();
    }

    // ---- DRIFT questions ----

    @Test
    @DisplayName("a refill asks about a habit that slipped and a goal that fell behind, after the seeds, in the account's language")
    void driftQuestionsAreAskedOnARefill() {
        Habit gym = seedDrift();
        history.save();

        List<SecondBrainQuestionDTO> open = service.refill(owner);

        assertThat(open).extracting(SecondBrainQuestionDTO::kind).containsExactly(
                SecondBrainQuestionKind.PROFILE_OBJECTIVES, SecondBrainQuestionKind.PROFILE_LIKES,
                SecondBrainQuestionKind.PROFILE_ABOUT, SecondBrainQuestionKind.DRIFT, SecondBrainQuestionKind.DRIFT);
        assertThat(open.subList(3, 5)).extracting(SecondBrainQuestionDTO::text).containsExactly(
                "You did \"Gym\" 2 of the last 4 times it came up. Did you stop, or is something else going on?",
                "The goal \"Save 5000\" has fallen behind its pace. What is holding it back?");
        assertThat(jdbc.queryForList("SELECT subject_type, subject_id FROM second_brain_questions "
                + "WHERE user_id = ? AND kind = 'DRIFT' ORDER BY created_at", owner.getId()))
                .extracting(row -> row.get("subject_type"), row -> row.get("subject_id"))
                .containsExactly(tuple("HABIT", gym.getId()), tuple("GOAL", goalId(owner, "Save 5000")));
        assertThat(service.refill(owner)).as("asked once, not on every refill").hasSize(5);
        assertThat(rows("second_brain_questions", owner)).isEqualTo(5);

        // Portuguese, with no pronoun for the habit.
        User falante = newUser("coach-pt", "pt");
        History dela = new History(falante);
        Habit academia = habit(falante, "Academia");
        dela.run(TODAY.minusDays(28), academia, 5, 0, 0)
                .on(TODAY.minusDays(7), academia, Was.LEFT).on(TODAY.minusDays(6), academia, Was.LEFT)
                .on(TODAY.minusDays(5), academia, Was.DONE).on(YESTERDAY, academia, Was.DONE).save();
        goal(falante, "Juntar 5000", 4d, 10d, TODAY.plusDays(5));
        entityManager.flush();
        assertThat(service.refill(falante).subList(3, 5)).extracting(SecondBrainQuestionDTO::text).containsExactly(
                "Você fez \"Academia\" 2 das últimas 4 vezes. Parou, ou aconteceu outra coisa?",
                "A meta \"Juntar 5000\" ficou para trás do ritmo. O que está segurando?");
    }

    @Test
    @DisplayName("a thing is not asked about again for 21 days, whatever became of the first question")
    void driftCoolDown() {
        Habit gym = seedDrift();
        history.save();
        profileFilled(owner);
        // Skipped an hour short of 21 days ago.
        UUID earlier = questionAbout(owner, SecondBrainQuestionKind.DRIFT, "SKIPPED", SecondBrainSubjectType.HABIT,
                gym.getId(), NOW.minus(Duration.ofDays(21)).plusSeconds(3600));

        assertThat(service.refill(owner)).extracting(SecondBrainQuestionDTO::text).containsExactly(
                "The goal \"Save 5000\" has fallen behind its pace. What is holding it back?");

        // The same question a second past 21 days old.
        jdbc.update("UPDATE second_brain_questions SET created_at = ? WHERE id = ?",
                Timestamp.from(NOW.minus(Duration.ofDays(21)).minusSeconds(1)), earlier);
        entityManager.clear();
        assertThat(service.refill(owner)).extracting(SecondBrainQuestionDTO::text).contains(
                "You did \"Gym\" 2 of the last 4 times it came up. Did you stop, or is something else going on?");
    }

    @Test
    @DisplayName("a drift question still open blocks a second one about the same thing, however old it is")
    void anOpenDriftQuestionBlocksASecondOne() {
        Habit gym = seedDrift();
        history.save();
        profileFilled(owner);
        // Asked a month ago and never answered. The cool-down alone would let it be asked again.
        questionAbout(owner, SecondBrainQuestionKind.DRIFT, "OPEN", SecondBrainSubjectType.HABIT,
                gym.getId(), NOW.minus(Duration.ofDays(30)));

        service.refill(owner);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM second_brain_questions WHERE user_id = ? "
                + "AND kind = 'DRIFT' AND subject_id = ?", Integer.class, owner.getId(), gym.getId()))
                .as("still the one question about Gym").isEqualTo(1);
    }

    @Test
    @DisplayName("at most two drift questions are open at once, and the third waits for one to be answered")
    void atMostTwoDriftQuestionsOpen() {
        seedDrift();
        goal(owner, "Marathon", 4d, 10d, TODAY.plusDays(9));
        history.save();
        profileFilled(owner);
        usesThePage(owner);

        List<SecondBrainQuestionDTO> open = service.refill(owner);
        assertThat(open).extracting(SecondBrainQuestionDTO::text).containsExactly(
                "You did \"Gym\" 2 of the last 4 times it came up. Did you stop, or is something else going on?",
                "The goal \"Save 5000\" has fallen behind its pace. What is holding it back?");
        assertThat(service.overview(owner).drift()).as("three things are drifting").hasSize(3);

        service.skip(owner, open.get(0).id());
        setClock(NOW.plusSeconds(60));
        assertThat(service.refill(owner)).extracting(SecondBrainQuestionDTO::text).containsExactly(
                "The goal \"Save 5000\" has fallen behind its pace. What is holding it back?",
                "The goal \"Marathon\" has fallen behind its pace. What is holding it back?");
    }

    @Test
    @DisplayName("no drift question past five open questions, and none for an account that never opened the page")
    void driftQuestionsNeedRoomAndAPageInUse() {
        seedDrift();
        history.save();
        List<SecondBrainDriftItemDTO> drift = signals.drift(owner, TODAY, store.enabledSources(owner.getId()));
        assertThat(drift).hasSize(2);

        assertThat(store.askDriftDue(owner, drift)).as("the account has no question, so it never opened the page").isZero();
        assertThat(rows("second_brain_questions", owner)).isZero();

        for (int i = 0; i < SecondBrainQuestion.MAX_OPEN; i++) {
            questionAbout(owner, SecondBrainQuestionKind.FOLLOW_UP, "OPEN", null, null, NOW.minusSeconds(60 + i));
        }
        assertThat(store.askDriftDue(owner, drift)).as("five are open").isZero();

        jdbc.update("UPDATE second_brain_questions SET status = 'SKIPPED' WHERE id = (SELECT id FROM "
                + "second_brain_questions WHERE user_id = ? AND status = 'OPEN' LIMIT 1)", owner.getId());
        entityManager.clear();
        assertThat(store.askDriftDue(owner, drift)).as("room for one").isEqualTo(1);
        assertThat(store.askDriftDue(owner, drift)).isZero();
    }

    @Test
    @DisplayName("with no model, the answer to a drift question becomes one note on the thing")
    void aDriftAnswerLeavesANote() {
        Habit gym = seedDrift();
        history.save();
        profileFilled(owner);
        usesThePage(owner);
        SecondBrainQuestionDTO aboutGym = service.refill(owner).get(0);

        SecondBrainAnswerResultDTO result = service.answer(owner, aboutGym.id(),
                new SecondBrainAnswerRequestDTO("  My knee has been bad since the race.  "));

        assertThat(result.question().status()).isEqualTo(SecondBrainQuestionStatus.ANSWERED);
        assertThat(result.learned()).as("an answer about a thing is a note, not a line of the profile").isEmpty();
        assertThat(result.notes()).extracting(SecondBrainNoteDTO::text, SecondBrainNoteDTO::subjectName)
                .containsExactly(tuple("My knee has been bad since the race.", "Gym"));
        entityManager.flush();
        assertThat(jdbc.queryForObject("SELECT subject_id FROM second_brain_notes WHERE user_id = ?", UUID.class,
                owner.getId())).isEqualTo(gym.getId());
    }

    // ---- WAITING and the order of a refill ----

    @Test
    @DisplayName("a refill opens the waiting question first, then the seeds, then drift, and the check-in only if there is still room")
    void theOrderOfARefill() {
        Habit gym = seedDrift();
        history.save();
        routine(owner, gym, Set.of(WeekDay.Wednesday));
        UUID waiting = questionAbout(owner, SecondBrainQuestionKind.NEW_THING, "WAITING", SecondBrainSubjectType.HABIT,
                gym.getId(), NOW.minus(Duration.ofDays(2)));
        assertThat(service.overview(owner).questions()).as("a waiting question is not on the page").isEmpty();
        assertThat(store.recentQuestions(owner.getId())).as("and was not asked yet").isEmpty();

        List<SecondBrainQuestionDTO> open = service.refill(owner);

        assertThat(open).extracting(SecondBrainQuestionDTO::kind).containsExactly(
                SecondBrainQuestionKind.NEW_THING, SecondBrainQuestionKind.PROFILE_OBJECTIVES,
                SecondBrainQuestionKind.PROFILE_LIKES, SecondBrainQuestionKind.PROFILE_ABOUT,
                SecondBrainQuestionKind.DRIFT);
        assertThat(open.get(0).id()).isEqualTo(waiting);
        assertThat(open.get(4).text()).as("the first drift item took the last slot").contains("\"Gym\"");
        assertThat(kinds(owner)).as("no second drift question and no check-in: five were open")
                .doesNotContain("CHECK_IN").containsOnlyOnce("DRIFT");
    }

    @Test
    @DisplayName("with the seeds behind it, a refill writes the drift questions before the check-in")
    void driftComesBeforeTheCheckIn() {
        Habit gym = seedDrift();
        history.save();
        routine(owner, gym, Set.of(WeekDay.Wednesday));
        profileFilled(owner);
        questionAbout(owner, SecondBrainQuestionKind.NEW_THING, "WAITING", SecondBrainSubjectType.HABIT, gym.getId(),
                NOW.minus(Duration.ofDays(2)));

        assertThat(service.refill(owner)).extracting(SecondBrainQuestionDTO::kind).containsExactly(
                SecondBrainQuestionKind.NEW_THING, SecondBrainQuestionKind.DRIFT, SecondBrainQuestionKind.DRIFT,
                SecondBrainQuestionKind.CHECK_IN);
    }

    @Test
    @DisplayName("waiting questions open oldest first while there is room, and the rest keep waiting ahead of the seeds")
    void waitingQuestionsOpenOldestFirst() {
        List<UUID> waiting = new ArrayList<>();
        for (int daysAgo = 6; daysAgo >= 1; daysAgo--) {
            waiting.add(questionAbout(owner, SecondBrainQuestionKind.NEW_THING, "WAITING", SecondBrainSubjectType.HABIT,
                    UUID.randomUUID(), NOW.minus(Duration.ofDays(daysAgo))));
        }

        List<SecondBrainQuestionDTO> open = service.refill(owner);

        assertThat(open).extracting(SecondBrainQuestionDTO::id).containsExactlyElementsOf(waiting.subList(0, 5));
        assertThat(jdbc.queryForList("SELECT id FROM second_brain_questions WHERE user_id = ? AND status = 'WAITING'",
                UUID.class, owner.getId())).containsExactly(waiting.get(5));
        assertThat(kinds(owner)).as("the seeds found no room").containsOnly("NEW_THING");

        // One answered slot goes to the question still waiting, not to a seed.
        service.skip(owner, open.get(0).id());
        assertThat(service.refill(owner)).extracting(SecondBrainQuestionDTO::id)
                .containsExactlyElementsOf(waiting.subList(1, 6));
        assertThat(kinds(owner)).containsOnly("NEW_THING");
    }

    // ---- helpers ----

    /** What {@link #seedFortnight} leaves behind that an assertion needs to name. */
    private record Fortnight(Category health, Category mind, Goal saving) {}

    /**
     * Two weeks of routine, mood and goals. The closed week: Gym done once in five with one
     * skip, Read and Meditate done all five times, Walk once on Saturday. The week before: Gym
     * and Read done four times each, Meditate left open three times.
     */
    private Fortnight seedFortnight() {
        Category health = category(owner, "Health");
        Category mind = category(owner, "Mind");
        Habit gym = habit(owner, "Gym", health);
        Habit read = habit(owner, "Read", mind);
        Habit meditate = habit(owner, "Meditate", mind);
        Habit walk = habit(owner, "Walk", health);

        history.run(WEEK_BEFORE, gym, 4, 0, 0).run(WEEK_BEFORE, read, 4, 0, 0).run(WEEK_BEFORE, meditate, 0, 3, 0)
                .on(WEEK, gym, Was.DONE).on(WEEK.plusDays(1), gym, Was.LEFT).on(WEEK.plusDays(2), gym, Was.LEFT)
                .on(WEEK.plusDays(3), gym, Was.SKIPPED).on(WEEK.plusDays(4), gym, Was.LEFT)
                .run(WEEK, read, 5, 0, 0).run(WEEK, meditate, 5, 0, 0)
                .on(WEEK.plusDays(5), walk, Was.DONE)
                .save();

        // A journal is written beside each level. Second Brain reads the level and never the text.
        moodService.upsert(owner, WEEK, new UpsertMoodEntryDTO(4, "a private line"));
        moodService.upsert(owner, WEEK.plusDays(1), new UpsertMoodEntryDTO(3, null));
        moodService.upsert(owner, WEEK.plusDays(2), new UpsertMoodEntryDTO(5, null));
        moodService.upsert(owner, WEEK_BEFORE, new UpsertMoodEntryDTO(2, null));
        moodService.upsert(owner, WEEK_BEFORE.plusDays(1), new UpsertMoodEntryDTO(3, null));

        completedGoal(owner, "Run 5k", WEEK.plusDays(2));
        completedGoal(owner, "Done earlier", WEEK_BEFORE.plusDays(1));
        completedGoal(owner, "Done since", WEEK.plusDays(7));
        Goal saving = goal(owner, "Save 5000", 4d, 10d, TODAY.plusDays(5));
        entityManager.flush();
        entityManager.clear();
        return new Fortnight(health, mind, saving);
    }

    /**
     * What drift needs: Gym kept five times out of five a few weeks ago and done twice in four
     * this last week, and a goal behind its pace with five days left. Not saved yet, so a test
     * can add to the same days.
     */
    private Habit seedDrift() {
        Habit gym = habit(owner, "Gym");
        history.run(TODAY.minusDays(28), gym, 5, 0, 0)
                .on(TODAY.minusDays(7), gym, Was.LEFT).on(TODAY.minusDays(6), gym, Was.LEFT)
                .on(TODAY.minusDays(5), gym, Was.DONE).on(YESTERDAY, gym, Was.DONE);
        goal(owner, "Save 5000", 4d, 10d, TODAY.plusDays(5));
        return gym;
    }

    /** Routine history for one account: one snapshot per day, written with {@link #save}. */
    private final class History {
        private final User user;
        private final DiaryRoutine routine;
        private final Map<LocalDate, RoutineSnapshot> days = new TreeMap<>();

        History(User user) {
            this.user = user;
            // Scheduled on Mondays only, so no check-in is due on the Wednesday the tests run on.
            this.routine = routine(user, habit(user, "Stretch"), Set.of(WeekDay.Monday));
        }

        History on(LocalDate day, Habit habit, Was was) {
            RoutineSnapshot snapshot = days.computeIfAbsent(day, date -> {
                RoutineSnapshot created = new RoutineSnapshot();
                created.setRoutine(routine);
                created.setUser(user);
                created.setSnapshotDate(date);
                created.setRoutineName(routine.getName());
                created.setRoutineIconId(routine.getIconId());
                created.setStructureJson("{\"sections\":[]}");
                created.setCompleted(false);
                created.setChecks(new ArrayList<>());
                return created;
            });
            SnapshotCheck check = new SnapshotCheck();
            check.setSnapshot(snapshot);
            check.setItemType(SnapshotItemType.HABIT);
            check.setItemName(habit.getName());
            check.setItemIconId("icon");
            check.setSectionName("Warm-up");
            check.setOriginalItemId(habit.getId());
            check.setDifficulty(3);
            check.setImportance(3);
            check.setChecked(was == Was.DONE);
            check.setSkipped(was == Was.SKIPPED);
            snapshot.getChecks().add(check);
            return this;
        }

        /** Once a day from {@code first}: done, then left open, then skipped. */
        History run(LocalDate first, Habit habit, int done, int left, int skipped) {
            for (int i = 0; i < done + left + skipped; i++) {
                on(first.plusDays(i), habit, i < done ? Was.DONE : i < done + left ? Was.LEFT : Was.SKIPPED);
            }
            return this;
        }

        void save() {
            snapshotRepository.saveAllAndFlush(days.values());
            entityManager.clear();
        }
    }

    private static long executions(Statistics statistics, String entity) {
        return Arrays.stream(statistics.getQueries())
                .filter(query -> query.contains(entity))
                .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionCount())
                .sum();
    }

    private void assertErrorKey(ThrowingCallable call, ErrorKey key) {
        assertThatThrownBy(call)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorKey())
                .isEqualTo(key);
    }

    private void setClock(Instant instant) {
        Object target = AopTestUtils.getTargetObject(store);
        ReflectionTestUtils.setField(target, "clock", Clock.fixed(instant, ZoneOffset.UTC));
    }

    private int rows(String table, User user) {
        entityManager.flush();
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?", Integer.class, user.getId());
    }

    private List<String> kinds(User user) {
        entityManager.flush();
        return jdbc.queryForList("SELECT kind FROM second_brain_questions WHERE user_id = ?", String.class,
                user.getId());
    }

    private UUID goalId(User user, String name) {
        return jdbc.queryForObject("SELECT id FROM goals WHERE user_id = ? AND name = ?", UUID.class,
                user.getId(), name);
    }

    /** An answered question from a month ago: the account has opened the page before. */
    private void usesThePage(User user) {
        questionAbout(user, SecondBrainQuestionKind.FOLLOW_UP, "ANSWERED", null, null, NOW.minus(Duration.ofDays(30)));
    }

    /** One fact of each kind, so a refill has no seed left to ask. */
    private void profileFilled(User user) {
        for (SecondBrainFactKind kind : SecondBrainFactKind.values()) {
            service.createFact(user, new SecondBrainFactRequestDTO(kind, "Known " + kind));
        }
    }

    /** A question written straight to the table, in the state and at the time a test needs. */
    private UUID questionAbout(User user, SecondBrainQuestionKind kind, String status, SecondBrainSubjectType type,
                               UUID subjectId, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO second_brain_questions (id, user_id, kind, text, status, subject_type, subject_id, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", id, user.getId(), kind.name(),
                "Asked " + id, status, type == null ? null : type.name(), subjectId, Timestamp.from(createdAt));
        return id;
    }

    private void storedReview(User user, LocalDate weekStart) {
        jdbc.update("INSERT INTO second_brain_weekly_reviews (id, user_id, week_start, facts, created_at) "
                + "VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), user.getId(), weekStart, EMPTY_FACTS,
                Timestamp.from(NOW));
    }

    private Category category(User user, String name) {
        Category category = new Category();
        category.setName(name);
        category.setIconId("icon");
        category.setUser(user);
        category.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        return categoryRepository.saveAndFlush(category);
    }

    private Habit habit(User user, String name, Category... categories) {
        Habit habit = new Habit();
        habit.setName(name);
        habit.setIconId("icon");
        habit.setImportance(3);
        habit.setDificulty(3);
        habit.setDescription("d");
        habit.setMotivationalPhrase("m");
        habit.setCategories(new ArrayList<>(List.of(categories)));
        habit.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        habit.setUser(user);
        return habitRepository.saveAndFlush(habit);
    }

    /** An open goal that started thirty days ago. Four of ten with five days left is behind its pace. */
    private Goal goal(User user, String name, double current, double target, LocalDate endDate) {
        Goal goal = new Goal();
        goal.setName(name);
        goal.setIconId("icon");
        goal.setTargetValue(target);
        goal.setCurrentValue(current);
        goal.setUnit("books");
        goal.setComplete(false);
        goal.setStartDate(TODAY.minusDays(30));
        goal.setEndDate(endDate);
        goal.setXpReward(0);
        goal.setUser(user);
        goal.setStatus(GoalStatus.IN_PROGRESS);
        goal.setTerm(GoalTerm.SHORT_TERM);
        goal.setCategories(new ArrayList<>());
        return goalRepository.saveAndFlush(goal);
    }

    private void completedGoal(User user, String name, LocalDate completedOn) {
        Goal goal = goal(user, name, 10d, 10d, completedOn);
        goal.setComplete(true);
        goal.setCompleteDate(completedOn);
        goal.setStatus(GoalStatus.COMPLETED);
        goalRepository.saveAndFlush(goal);
    }

    /** One routine with one section holding the habit, scheduled on the given days. */
    private DiaryRoutine routine(User user, Habit habit, Set<WeekDay> days) {
        Schedule schedule = new Schedule();
        schedule.setDays(days);
        schedule = scheduleRepository.saveAndFlush(schedule);

        DiaryRoutine routine = new DiaryRoutine();
        routine.setName("Morning");
        routine.setIconId("icon");
        routine.setUser(user);
        routine.setSchedule(schedule);
        routine.setXpProgress(new XpProgress(0D, 0, 0D, 50D));

        RoutineSection section = new RoutineSection();
        section.setName("Warm-up");
        section.setIconId("icon");
        section.setStartTime(LocalTime.of(6, 0));
        section.setEndTime(LocalTime.of(7, 0));
        section.setOrderIndex(0);
        section.setFavorite(false);
        section.setRoutine(routine);

        HabitGroup group = new HabitGroup();
        group.setHabit(habit);
        group.setRoutineSection(section);
        group.setStartTime(LocalTime.of(6, 0));
        group.setEndTime(LocalTime.of(6, 30));
        group.setHabitGroupChecks(new ArrayList<>());

        section.setHabitGroups(new ArrayList<>(List.of(group)));
        section.setTaskGroups(new ArrayList<>());
        routine.setRoutineSections(new ArrayList<>(List.of(section)));
        return diaryRoutineRepository.saveAndFlush(routine);
    }

    private User newUser(String tag, String language) {
        User user = new User();
        user.setName(tag);
        user.setEmail(tag + "-" + UUID.randomUUID() + "@test.com");
        user.setPassword("password123");
        user.setGoogleAccount(false);
        user.setTimezone("UTC");
        user.setLanguageInUse(language);
        user.setCompletedDays(new HashSet<>());
        user.setXpDecayStrategy(XpDecayStrategy.GRADUAL);
        user.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        return userRepository.saveAndFlush(user);
    }
}
