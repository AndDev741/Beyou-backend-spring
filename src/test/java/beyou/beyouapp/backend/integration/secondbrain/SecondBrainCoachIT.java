package beyou.beyouapp.backend.integration.secondbrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import beyou.beyouapp.backend.domain.common.XpProgress;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.goal.GoalRepository;
import beyou.beyouapp.backend.domain.goal.GoalStatus;
import beyou.beyouapp.backend.domain.goal.GoalTerm;
import beyou.beyouapp.backend.domain.habit.Habit;
import beyou.beyouapp.backend.domain.habit.HabitRepository;
import beyou.beyouapp.backend.domain.routine.snapshot.XpDecayStrategy;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainCoachService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainCoachService.Outcome;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainStore;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO;
import beyou.beyouapp.backend.notification.EmailService;
import beyou.beyouapp.backend.notification.SecondBrainReviewMail;
import beyou.beyouapp.backend.notification.engagement.EngagementNudgeService;
import beyou.beyouapp.backend.notification.engagement.NudgeKind;
import beyou.beyouapp.backend.notification.preferences.NotificationPreferencesService;
import beyou.beyouapp.backend.notification.preferences.dto.UpdateNotificationPreferencesDTO;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import beyou.beyouapp.backend.user.UserService;

/**
 * The daily Second Brain pass for one account: what it writes for somebody who did not open
 * the page, and every reason it has to send no mail. A mail nobody asked for is worse than a
 * mail that is a day late, so most of this class is about silence.
 *
 * <p>Not {@code @Transactional}: the pass records each mail in a transaction of its own
 * ({@code EngagementNudgeService.recordSend}), which could not see a user this test had not
 * committed. Every account is deleted afterwards.
 *
 * <p>The mailer is a mock. What the two mails say is {@code EmailServiceSecondBrainTest}.
 */
@TestPropertySource(properties = {
        "engagement.daily-cap=2",
        "engagement.min-days-between=3"
})
class SecondBrainCoachIT extends AbstractIntegrationTest {

    /** A Wednesday at noon UTC. The last closed week ended on Sunday the 22nd, three days ago. */
    private static final Instant NOW = Instant.parse("2026-11-25T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    private static final LocalDate WEEK = LocalDate.of(2026, 11, 16);

    @MockitoBean private EmailService emailService;

    @Autowired private SecondBrainCoachService coach;
    @Autowired private SecondBrainService service;
    @Autowired private SecondBrainStore store;
    @Autowired private NotificationPreferencesService preferencesService;
    @Autowired private EngagementNudgeService nudgeService;
    @Autowired private UserRepository userRepository;
    @Autowired private UserService userService;
    @Autowired private GoalRepository goalRepository;
    @Autowired private HabitRepository habitRepository;
    @Autowired private JdbcTemplate jdbc;

    private final List<User> accounts = new ArrayList<>();
    private User user;

    @BeforeEach
    void seed() {
        reset(emailService);
        setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        user = account(true);
    }

    @AfterEach
    void cleanUp() {
        setClock(Clock.systemDefaultZone());
        for (User account : accounts) {
            userRepository.findById(account.getId()).ifPresent(userService::deleteUser);
        }
    }

    // ---- who the pass is for ----

    @Test
    @DisplayName("an account that never opened Second Brain gets no review, no question and no mail, whatever it opted in to")
    void nothingForAnAccountThatDoesNotUseThePage() {
        aCompletedGoalLastWeek(user);
        aGoalBehind(user);
        optIn(user);

        Outcome outcome = coach.considerAccount(user);

        assertThat(outcome).isEqualTo(new Outcome(false, 0, null));
        assertThat(count("second_brain_weekly_reviews", user)).isZero();
        assertThat(count("second_brain_questions", user)).isZero();
        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("without the opt-in the review is written and the drift question asked, and nothing is mailed")
    void itWorksWithoutMailForAnAccountThatDidNotOptIn() {
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        aGoalBehind(user);
        // A preferences row with every other mail on. Second Brain's own switch is what counts.
        preferencesService.update(user, new UpdateNotificationPreferencesDTO(true, true, null, null, null));

        Outcome outcome = coach.considerAccount(user);

        assertThat(outcome).isEqualTo(new Outcome(true, 1, null));
        assertThat(service.reviews(user, 12)).extracting(SecondBrainWeeklyReviewDTO::weekStart).containsExactly(WEEK);
        assertThat(jdbc.queryForList("SELECT text FROM second_brain_questions WHERE user_id = ? AND kind = 'DRIFT'",
                String.class, user.getId()))
                .containsExactly("The goal \"Save 5000\" has fallen behind its pace. What is holding it back?");
        verifyNoInteractions(emailService);
        assertThat(count("notification_sends", user)).isZero();

        // The next morning finds both written and writes neither again.
        assertThat(coach.considerAccount(user)).isEqualTo(new Outcome(false, 0, null));
    }

    // ---- the weekly review mail ----

    @Test
    @DisplayName("the review is mailed once, handed over before it is recorded, with the week's numbers and the unsubscribe token")
    void theReviewMailGoesOutOnce() {
        // Monday: the week ended yesterday, so the two mornings after this one are still inside
        // the three days and only the recorded send keeps them quiet.
        LocalDate monday = TODAY.minusDays(2);
        setClock(Clock.fixed(NOW.minus(Duration.ofDays(2)), ZoneOffset.UTC));
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        String token = optIn(user);
        List<Integer> recordedWhenHandedOver = new ArrayList<>();
        ArgumentCaptor<SecondBrainReviewMail> mail = ArgumentCaptor.forClass(SecondBrainReviewMail.class);
        doAnswer(call -> recordedWhenHandedOver.add(count("notification_sends", user)))
                .when(emailService).sendSecondBrainWeeklyReview(eq(user.getEmail()), mail.capture(), eq(token), eq("en"));

        Outcome outcome = coach.considerAccount(user);

        assertThat(outcome).isEqualTo(new Outcome(true, 0, NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW));
        assertThat(recordedWhenHandedOver).as("sent first, recorded second").containsExactly(0);
        assertThat(mail.getValue()).isEqualTo(
                new SecondBrainReviewMail(null, null, List.of(), 0, List.of("Run 5k"), List.of(), null));
        assertThat(sends(user)).containsExactly("SECOND_BRAIN_WEEKLY_REVIEW " + monday);

        // Later the same morning, on Tuesday and on Wednesday: the review has had its mail.
        assertThat(coach.considerAccount(user).mailed()).isNull();
        setClock(Clock.fixed(NOW.minus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertThat(coach.considerAccount(user).mailed()).isNull();
        setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(coach.considerAccount(user).mailed()).isNull();
        verify(emailService, times(1)).sendSecondBrainWeeklyReview(anyString(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("a review the person already opened is not mailed")
    void aSeenReviewIsNotMailed() {
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        optIn(user);
        service.markReviewSeen(user, service.writeReview(user).orElseThrow().id());

        assertThat(coach.considerAccount(user).mailed()).isNull();
        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("the review is mailed up to three days after its week ended, and not on the fourth")
    void theReviewMailHasThreeDays() {
        User late = account(true);
        for (User account : List.of(user, late)) {
            usesThePage(account);
            aCompletedGoalLastWeek(account);
            optIn(account);
        }

        // Wednesday: the week ended on Sunday, three days ago.
        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW);

        // Thursday, for an account the pass did not reach until then.
        setClock(Clock.fixed(NOW.plus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertThat(coach.considerAccount(late)).as("still written, since the page shows it")
                .isEqualTo(new Outcome(true, 0, null));
        verify(emailService, never()).sendSecondBrainWeeklyReview(eq(late.getEmail()), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("an address nobody verified is never mailed")
    void anUnverifiedAddressIsNotMailed() {
        User unverified = account(false);
        usesThePage(unverified);
        aCompletedGoalLastWeek(unverified);
        optIn(unverified);

        assertThat(coach.considerAccount(unverified)).isEqualTo(new Outcome(true, 0, null));
        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("a send that fails records nothing, and the next pass tries again")
    void aFailedSendIsTriedAgain() {
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        optIn(user);
        doThrow(new IllegalStateException("smtp down")).when(emailService)
                .sendSecondBrainWeeklyReview(anyString(), any(), anyString(), anyString());

        assertThat(coach.considerAccount(user)).isEqualTo(new Outcome(true, 0, null));
        assertThat(count("notification_sends", user)).isZero();

        reset(emailService);
        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW);
        assertThat(sends(user)).hasSize(1);
    }

    @Test
    @DisplayName("the review mail is not held back by a nudge sent yesterday: it is the mail the person asked for")
    void theReviewMailIgnoresTheGapBetweenNudges() {
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        optIn(user);
        nudgeService.recordSend(user, NudgeKind.XP_RECOVERY_WINDOW, TODAY.minusDays(1));

        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW);
    }

    // ---- the drift mail ----

    @Test
    @DisplayName("a drift question open for two days is mailed with its thing's name, and one asked yesterday is not")
    void aDriftQuestionIsMailedAfterTwoDays() {
        usesThePage(user);
        String token = optIn(user);
        Goal gym = behind(user, "Gym");
        driftQuestion(user, gym, "Asked yesterday", NOW.minus(Duration.ofDays(1)));

        assertThat(coach.considerAccount(user)).isEqualTo(new Outcome(false, 0, null));
        verifyNoInteractions(emailService);

        // Tomorrow that question is two days old.
        setClock(Clock.fixed(NOW.plus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_DRIFT);
        verify(emailService).sendSecondBrainDrift(user.getEmail(), "Gym", List.of("Asked yesterday"), token, "en");
        assertThat(sends(user)).containsExactly("SECOND_BRAIN_DRIFT " + TODAY.plusDays(1));
    }

    @Test
    @DisplayName("one drift mail carries the three oldest open questions and is named after the oldest one's thing")
    void aDriftMailCarriesThreeQuestions() {
        usesThePage(user);
        optIn(user);
        Goal gym = behind(user, "Gym");
        Goal read = behind(user, "Read");
        driftQuestion(user, read, "About Read, the oldest", NOW.minus(Duration.ofDays(5)));
        driftQuestion(user, gym, "About Gym", NOW.minus(Duration.ofDays(4)));
        driftQuestion(user, gym, "Third", NOW.minus(Duration.ofDays(3)));
        driftQuestion(user, gym, "Fourth", NOW.minus(Duration.ofDays(2)));

        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_DRIFT);

        verify(emailService).sendSecondBrainDrift(eq(user.getEmail()), eq("Read"),
                eq(List.of("About Read, the oldest", "About Gym", "Third")), anyString(), eq("en"));
    }

    @Test
    @DisplayName("a drift question about a thing that is no longer drifting is not mailed")
    void aRecoveredThingIsNotMailed() {
        usesThePage(user);
        optIn(user);
        // A habit nobody is leaving: no routine history at all, so it is not in the drift list.
        driftQuestion(user, habit(user, "Gym"), "About a habit that came back", NOW.minus(Duration.ofDays(5)));
        // A goal that was behind when it was asked about, and was finished since.
        Goal saved = behind(user, "Save 5000");
        driftQuestion(user, saved, "About a goal that caught up", NOW.minus(Duration.ofDays(4)));
        saved.setCurrentValue(10d);
        saved.setComplete(true);
        saved.setCompleteDate(TODAY.minusDays(1));
        saved.setStatus(GoalStatus.COMPLETED);
        goalRepository.saveAndFlush(saved);

        assertThat(coach.considerAccount(user).mailed()).isNull();
        verifyNoInteractions(emailService);
        assertThat(count("notification_sends", user)).isZero();

        // A second goal falls behind and has its own old question: only that one is mailed.
        Goal read = behind(user, "Read 12 books");
        driftQuestion(user, read, "About a goal still behind", NOW.minus(Duration.ofDays(3)));

        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_DRIFT);
        verify(emailService).sendSecondBrainDrift(eq(user.getEmail()), eq("Read 12 books"),
                eq(List.of("About a goal still behind")), anyString(), eq("en"));
    }

    @Test
    @DisplayName("drift mails are seven days apart")
    void driftMailsAreSevenDaysApart() {
        usesThePage(user);
        optIn(user);
        driftQuestion(user, behind(user, "Gym"), "Still open", NOW.minus(Duration.ofDays(10)));
        nudgeService.recordSend(user, NudgeKind.SECOND_BRAIN_DRIFT, TODAY.minusDays(6));

        assertThat(coach.considerAccount(user).mailed()).as("six days after the last one").isNull();
        verifyNoInteractions(emailService);

        setClock(Clock.fixed(NOW.plus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertThat(coach.considerAccount(user).mailed()).as("seven days after it")
                .isEqualTo(NudgeKind.SECOND_BRAIN_DRIFT);
    }

    @Test
    @DisplayName("a drift mail waits out the gap between engagement mails, whoever sent the last one")
    void aDriftMailWaitsForTheGapBetweenMails() {
        usesThePage(user);
        optIn(user);
        driftQuestion(user, behind(user, "Gym"), "Still open", NOW.minus(Duration.ofDays(10)));
        nudgeService.recordSend(user, NudgeKind.XP_RECOVERY_WINDOW, TODAY.minusDays(2));

        assertThat(coach.considerAccount(user).mailed()).as("two days after a nudge, and the gap is three").isNull();

        setClock(Clock.fixed(NOW.plus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_DRIFT);
    }

    @Test
    @DisplayName("with a review and a drift question both due, one mail goes out and it is the review")
    void atMostOneMailAndTheReviewFirst() {
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        optIn(user);
        driftQuestion(user, behind(user, "Gym"), "Still open", NOW.minus(Duration.ofDays(10)));

        assertThat(coach.considerAccount(user).mailed()).isEqualTo(NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW);

        verify(emailService, never()).sendSecondBrainDrift(anyString(), anyString(), anyList(), anyString(), anyString());
        assertThat(sends(user)).hasSize(1);
    }

    // ---- the budget ----

    @Test
    @DisplayName("the pass spends the same daily budget as the nudges, and sends nothing once it is gone")
    void theDailyBudgetHoldsTheMailBack() {
        usesThePage(user);
        aCompletedGoalLastWeek(user);
        optIn(user);
        // The cap is two in this class, and two mails already went out today to other accounts.
        nudgeService.recordSend(account(true), NudgeKind.XP_RECOVERY_WINDOW, TODAY);
        nudgeService.recordSend(account(true), NudgeKind.SECOND_BRAIN_DRIFT, TODAY);

        assertThat(coach.considerAccount(user)).as("the review is written all the same")
                .isEqualTo(new Outcome(true, 0, null));
        verifyNoInteractions(emailService);
    }

    // ---- helpers ----

    private void setClock(Clock clock) {
        Object target = AopTestUtils.getTargetObject(store);
        ReflectionTestUtils.setField(target, "clock", clock);
    }

    private int count(String table, User account) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?", Integer.class,
                account.getId());
    }

    private List<String> sends(User account) {
        return jdbc.queryForList("SELECT kind || ' ' || sent_on FROM notification_sends WHERE user_id = ? "
                + "ORDER BY sent_on", String.class, account.getId());
    }

    /** Turns Second Brain mail on and answers the token its mails carry. */
    private String optIn(User account) {
        return preferencesService.update(account, new UpdateNotificationPreferencesDTO(null, null, null, null, true))
                .getUnsubscribeToken();
    }

    /** An answered question from a month ago: the account has opened the page before. */
    private void usesThePage(User account) {
        jdbc.update("INSERT INTO second_brain_questions (id, user_id, kind, text, status, created_at) "
                + "VALUES (?, ?, 'FOLLOW_UP', 'Asked a month ago', 'ANSWERED', ?)", UUID.randomUUID(),
                account.getId(), Timestamp.from(NOW.minus(Duration.ofDays(30))));
    }

    private void driftQuestion(User account, Goal about, String text, Instant createdAt) {
        jdbc.update("INSERT INTO second_brain_questions (id, user_id, kind, text, status, subject_type, subject_id, "
                + "created_at) VALUES (?, ?, 'DRIFT', ?, 'OPEN', 'GOAL', ?, ?)", UUID.randomUUID(), account.getId(),
                text, about.getId(), Timestamp.from(createdAt));
    }

    private void driftQuestion(User account, Habit about, String text, Instant createdAt) {
        jdbc.update("INSERT INTO second_brain_questions (id, user_id, kind, text, status, subject_type, subject_id, "
                + "created_at) VALUES (?, ?, 'DRIFT', ?, 'OPEN', 'HABIT', ?, ?)", UUID.randomUUID(), account.getId(),
                text, about.getId(), Timestamp.from(createdAt));
    }

    /**
     * A goal that is in today's drift list, and still is a week on: four of ten with ten days
     * left, thirty days in. A drift mail only goes out about a thing that is still drifting.
     */
    private Goal behind(User account, String name) {
        return goal(account, name, 4d, 10d, TODAY.plusDays(10));
    }

    /** What gives the closed week something to say. */
    private void aCompletedGoalLastWeek(User account) {
        Goal goal = goal(account, "Run 5k", 5d, 5d, WEEK.plusDays(6));
        goal.setComplete(true);
        goal.setCompleteDate(WEEK.plusDays(2));
        goal.setStatus(GoalStatus.COMPLETED);
        goalRepository.saveAndFlush(goal);
    }

    /** Four of ten with five days left, thirty days in: behind its pace, so the pass asks about it. */
    private void aGoalBehind(User account) {
        goal(account, "Save 5000", 4d, 10d, TODAY.plusDays(5));
    }

    private Goal goal(User account, String name, double current, double target, LocalDate endDate) {
        Goal goal = new Goal();
        goal.setName(name);
        goal.setIconId("icon");
        goal.setTargetValue(target);
        goal.setCurrentValue(current);
        goal.setUnit("km");
        goal.setComplete(false);
        goal.setStartDate(TODAY.minusDays(30));
        goal.setEndDate(endDate);
        goal.setXpReward(0);
        goal.setUser(account);
        goal.setStatus(GoalStatus.IN_PROGRESS);
        goal.setTerm(GoalTerm.SHORT_TERM);
        goal.setCategories(new ArrayList<>());
        return goalRepository.saveAndFlush(goal);
    }

    private Habit habit(User account, String name) {
        Habit habit = new Habit();
        habit.setName(name);
        habit.setIconId("icon");
        habit.setImportance(3);
        habit.setDificulty(3);
        habit.setDescription("d");
        habit.setMotivationalPhrase("m");
        habit.setCategories(new ArrayList<>());
        habit.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        habit.setUser(account);
        return habitRepository.saveAndFlush(habit);
    }

    private User account(boolean verified) {
        User account = new User();
        account.setName("coach");
        account.setEmail("coach-" + UUID.randomUUID() + "@test.com");
        account.setPassword("password123");
        account.setGoogleAccount(false);
        account.setEmailVerified(verified);
        account.setTimezone("UTC");
        account.setLanguageInUse("en");
        account.setCompletedDays(new HashSet<>());
        account.setXpDecayStrategy(XpDecayStrategy.GRADUAL);
        account.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        account = userRepository.saveAndFlush(account);
        accounts.add(account);
        return account;
    }
}
