package beyou.beyouapp.backend.domain.secondbrain;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO;
import beyou.beyouapp.backend.notification.EmailService;
import beyou.beyouapp.backend.notification.SecondBrainReviewMail;
import beyou.beyouapp.backend.notification.engagement.EngagementNudgeService;
import beyou.beyouapp.backend.notification.engagement.NotificationSendRepository;
import beyou.beyouapp.backend.notification.engagement.NudgeKind;
import beyou.beyouapp.backend.notification.preferences.NotificationPreferences;
import beyou.beyouapp.backend.notification.preferences.NotificationPreferencesService;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * What the daily coach pass does for one account: write the week's review when the person was
 * not on the page to ask for it, ask about what they are drifting from, and mail them when
 * they said they want that.
 *
 * <p>Split from {@link SecondBrainCoachScheduler} the way {@code EngagementNudgeService} is
 * split from its scheduler: the scheduler decides whose turn it is and when, this decides what
 * and whether.
 *
 * <p><b>Not {@code @Transactional}, and must not become so.</b> The first step can call a
 * model ({@link SecondBrainService#writeReview}), and the mail goes out between a read and the
 * row that records it. Every step is its own short transaction in the beans it calls.
 *
 * <p>The rules that live here and nowhere else are who is mailed and when. An account is
 * mailed only when it turned Second Brain mail on, its address is verified, and the daily cap
 * the engagement nudges count against still has room. Then at most one mail per pass: the
 * week's closing, or else a drift question.
 *
 * <p><b>Send first, record second</b>, as the nudges do and for their reason: a row written
 * ahead of a failed send would claim a mail that never arrived, and the person would not get
 * it on the next pass either.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SecondBrainCoachService {

    /** How long after its week ended a review is still mailed. Later it is last week's news. */
    static final int REVIEW_MAIL_DAYS = 3;
    /**
     * How long a drift question has to sit open before it is mailed, in days of the account's
     * calendar. The mail is for a person who has not been in the app, and one who has was
     * already asked there.
     */
    static final int DRIFT_MAIL_AFTER_DAYS = 2;
    /** The gap between two drift mails to one account, in days of its calendar. */
    static final int DRIFT_MAIL_GAP_DAYS = 7;
    /** How many open drift questions one mail carries. */
    static final int DRIFT_MAIL_QUESTIONS = 3;

    private final SecondBrainService secondBrainService;
    private final SecondBrainStore store;
    private final SecondBrainSignals signals;
    private final SecondBrainReviews reviews;
    private final SecondBrainNotes notes;
    private final NotificationPreferencesService preferencesService;
    private final NotificationSendRepository sendRepository;
    private final EngagementNudgeService nudgeService;
    private final EmailService emailService;

    /**
     * What one pass did for one account.
     *
     * @param mailed the kind of mail that went out, or null when none did
     */
    public record Outcome(boolean reviewWritten, int questionsAsked, NudgeKind mailed) {

        static final Outcome NOTHING = new Outcome(false, 0, null);
    }

    /**
     * Runs the three steps for one account, in order. Nothing happens for an account that does
     * not use Second Brain: it never opened the page, so it never asked for any of this.
     *
     * <p>The account's day comes from the store's clock, the one the page reads, so the pass
     * and the page agree on which week is the last closed one.
     */
    public Outcome considerAccount(User user) {
        UUID userId = user.getId();
        if (!store.usesSecondBrain(userId)) {
            return Outcome.NOTHING;
        }
        LocalDate today = store.today(user);
        LocalDate week = SecondBrainWeek.lastClosedStart(today);

        // 1. The week's review. writeReview decides for itself whether there is anything to
        //    write, and a failed model call leaves the review without its paragraph.
        boolean hadReview = reviews.forWeek(userId, week).isPresent();
        boolean hasReview = secondBrainService.writeReview(user).isPresent();

        // 2. The drift questions that are due. The store decides which.
        List<SecondBrainDriftItemDTO> drift = signals.drift(user, today, store.enabledSources(userId));
        int asked = store.askDriftDue(user, drift);

        // 3. At most one mail.
        return new Outcome(hasReview && !hadReview, asked, mail(user, today, week, drift));
    }

    /**
     * Sends at most one mail and answers its kind, or null.
     *
     * <p>The weekly review goes first and is not held back by the gap between engagement
     * mails: it comes once a week on its own day, and the person asked for exactly it. The
     * drift mail is the one that can pile up on top of a nudge, so it waits out the gap.
     */
    private NudgeKind mail(User user, LocalDate today, LocalDate week, List<SecondBrainDriftItemDTO> drift) {
        if (user.getEmail() == null || user.getEmail().isBlank() || !user.isEmailVerified()) {
            return null;
        }
        Optional<NotificationPreferences> optedIn = preferencesService.secondBrainMailTarget(user.getId());
        if (optedIn.isEmpty() || !nudgeService.dailyBudgetRemaining(today)) {
            return null;
        }
        String token = optedIn.get().getUnsubscribeToken();

        Optional<SecondBrainReviews.Stored> review = reviewToMail(user.getId(), today, week);
        if (review.isPresent()) {
            return send(user, NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW, today, () ->
                    emailService.sendSecondBrainWeeklyReview(user.getEmail(), reviewMail(review.get()), token,
                            user.getLanguageInUse()));
        }

        List<SecondBrainQuestion> open = driftToMail(user, today, drift);
        if (open.isEmpty()) {
            return null;
        }
        // The thing the oldest question is about names the mail. Its question is deleted with
        // it, so it is there; if it went in the last instant, the mail waits for tomorrow.
        Optional<SecondBrainSubject> thing = notes.live(user.getId(), open.get(0).getSubjectType(),
                open.get(0).getSubjectId());
        if (thing.isEmpty()) {
            return null;
        }
        List<String> questions = open.stream().limit(DRIFT_MAIL_QUESTIONS).map(SecondBrainQuestion::getText).toList();
        return send(user, NudgeKind.SECOND_BRAIN_DRIFT, today, () ->
                emailService.sendSecondBrainDrift(user.getEmail(), thing.get().name(), questions, token,
                        user.getLanguageInUse()));
    }

    /**
     * The last closed week's review, when it is due a mail: nobody has opened it, its week
     * ended at most {@link #REVIEW_MAIL_DAYS} days ago, and no review mail was recorded since
     * the week ended. The last condition is what makes it once per review, on whichever of
     * those mornings it first goes out.
     */
    private Optional<SecondBrainReviews.Stored> reviewToMail(UUID userId, LocalDate today, LocalDate week) {
        return reviews.forWeek(userId, week)
                .filter(review -> review.seenAt() == null)
                .filter(review -> !today.isAfter(review.weekEnd().plusDays(REVIEW_MAIL_DAYS)))
                .filter(review -> !sendRepository.existsByUserIdAndKindAndSentOnGreaterThan(
                        userId, NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW, review.weekEnd()));
    }

    /**
     * The open drift questions about things that are still drifting this morning, when one is
     * due a mail: it has been open for at least {@link #DRIFT_MAIL_AFTER_DAYS} days, no drift
     * mail went out in the last {@link #DRIFT_MAIL_GAP_DAYS}, and the gap between any two
     * engagement mails holds. Empty otherwise. GONE_QUIET has no question, so it never mails.
     *
     * <p>A question stays open until the person answers or skips it, and the thing it asks
     * about can recover in the meantime: the goal caught up, the habit came back. Mailing
     * "the goal has fallen behind" about a goal that is on pace again, or finished, would be
     * wrong, so a question only counts while its thing is in today's drift list.
     *
     * @param drift what {@link SecondBrainSignals#drift} says for today, the list the page shows
     */
    private List<SecondBrainQuestion> driftToMail(User user, LocalDate today, List<SecondBrainDriftItemDTO> drift) {
        List<SecondBrainQuestion> open = store.openDriftQuestions(user.getId()).stream()
                .filter(question -> drift.stream().anyMatch(item ->
                        item.subjectType() == question.getSubjectType()
                                && item.subjectId() != null
                                && item.subjectId().equals(question.getSubjectId())))
                .toList();
        ZoneId zone = UserDateResolver.zoneOf(user);
        boolean waitedLongEnough = open.stream().anyMatch(question ->
                !question.getCreatedAt().atZone(zone).toLocalDate().isAfter(today.minusDays(DRIFT_MAIL_AFTER_DAYS)));
        if (!waitedLongEnough
                || sendRepository.existsByUserIdAndKindAndSentOnGreaterThan(
                        user.getId(), NudgeKind.SECOND_BRAIN_DRIFT, today.minusDays(DRIFT_MAIL_GAP_DAYS))
                || nudgeService.mailedTooRecently(user, today)) {
            return List.of();
        }
        return open;
    }

    /** Hands the mail over, then records it. A failed send records nothing and is tried again tomorrow. */
    private NudgeKind send(User user, NudgeKind kind, LocalDate today, Runnable mail) {
        try {
            mail.run();
        } catch (RuntimeException e) {
            // Swallowed, like a failed nudge: one dead mailbox must not end the pass for
            // everybody after it. The ERROR log is the alert.
            log.error("Second Brain mail {} failed to send for user {}", kind, user.getId(), e);
            return null;
        }
        try {
            nudgeService.recordSend(user, kind, today);
        } catch (RuntimeException e) {
            // The mail went out and its row did not. Two passes raced on the same account and
            // day, or the database refused the row. Worth knowing either way: without the row
            // the next pass may send it again.
            log.warn("Second Brain mail {} to user {} was sent but not recorded: {}", kind, user.getId(),
                    e.getMessage());
        }
        return kind;
    }

    /** A stored review as the mail words it. No mood: {@link SecondBrainReviewMail} has no field for it. */
    private static SecondBrainReviewMail reviewMail(SecondBrainReviews.Stored review) {
        SecondBrainReviewFacts facts = review.facts();
        SecondBrainWeeklyReviewDTO.Routine routine = facts.routine();
        List<String> slipping = new ArrayList<>();
        if (routine != null) {
            routine.slipping().stream().limit(SecondBrainReviewMail.MAX_SLIPPING)
                    .forEach(item -> slipping.add(item.name()));
        }
        SecondBrainWeeklyReviewDTO.Goals goals = facts.goals();
        return new SecondBrainReviewMail(
                routine == null ? null : routine.percent(),
                routine == null ? null : routine.previousPercent(),
                slipping,
                facts.steadyCount(),
                goals == null ? List.of() : goals.completed().stream().map(SecondBrainWeeklyReviewDTO.GoalDone::name).toList(),
                goals == null ? List.of() : goals.moved().stream()
                        .map(goal -> new SecondBrainReviewMail.MovedGoal(goal.name(), goal.from(), goal.to(), goal.unit()))
                        .toList(),
                review.text());
    }
}
