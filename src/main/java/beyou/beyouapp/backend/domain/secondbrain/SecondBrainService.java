package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.domain.aiAgent.llm.LlmProperties;
import beyou.beyouapp.backend.domain.briefing.dto.BriefingSecondBrain;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainStore.RefillPlan;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAnswerRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAnswerResultDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainInsightDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainNoteDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainNoteRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOldNoteRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOldNoteResultDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainQuestionDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOverviewDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainSourceDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.notification.preferences.NotificationPreferencesService;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Second Brain: what Beyou understands about a person, and how they steer it. Step 1 is the
 * profile and the interview; step 2 is the memory, dated notes about the person's things; step
 * 3 looks back and speaks up: a review of each closed week, the patterns of eight of them, and
 * what the person is drifting from.
 *
 * <p>The page is one read ({@link #overview}) that writes nothing. The interview, the profile
 * and the switches are small writes in {@link SecondBrainStore}, the notes in
 * {@link SecondBrainNotes}, the weekly reviews in {@link SecondBrainReviews}. Four routes call
 * a model: {@link #refill}, {@link #answer}, {@link #refreshInsight} and {@link #writeReview}.
 *
 * <p><b>Those four are not {@code @Transactional}, and must not become so.</b> A model call
 * can take most of a minute, and a transaction held across it keeps one of the pool's ten
 * connections for that long. Each one reads what the prompt needs in a short transaction, calls
 * the model with none open, and writes what came back in another short one. The store's
 * methods join a transaction the caller already holds, so marking one of these methods, or the
 * class, would quietly bring the long hold back.
 *
 * <p>Whether a model exists at all is {@link LlmProperties#isConfigured()}. Without one the
 * page still works: seeds and check-ins are asked, an answer to a profile question becomes a
 * fact as written, an answer about a thing becomes a note as written, a weekly review is
 * written with its numbers and no paragraph, and only the overview refresh answers
 * {@code AI_UNAVAILABLE}. Everything step 3 shows is computed from numbers on the server; the
 * model only writes prose over finished facts.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SecondBrainService {

    /**
     * How long after a review was written without its paragraph the page still asks for one.
     * Past it the week is old news, and a paragraph about it would arrive under the next
     * week's review.
     */
    static final Duration REVIEW_TEXT_RETRY = Duration.ofDays(7);
    /** How long after its week ended an unseen review is still worth a line in the morning dialog. */
    static final int BRIEFING_REVIEW_DAYS = 7;

    private final SecondBrainStore store;
    private final SecondBrainNotes notes;
    private final SecondBrainSignals signals;
    private final SecondBrainReviews reviews;
    private final SecondBrainAi ai;
    private final LlmProperties llm;
    private final NotificationPreferencesService notificationPreferences;

    /**
     * Accounts whose follow-ups are being written right now.
     *
     * <p>The page asks for a refill when it mounts, and a page that mounts twice would pay for
     * two model calls to keep one answer: the store drops the second set (see
     * {@link SecondBrainStore#addFollowUps}), but only after it was generated. In memory, so it
     * holds on one instance only; the store's rule is what holds across instances.
     */
    private final Set<UUID> writingFollowUps = ConcurrentHashMap.newKeySet();

    /**
     * Accounts whose weekly review paragraph is being written right now.
     *
     * <p>The page asks for the review when it mounts and the coach pass asks for it every
     * morning, so two requests for one week are ordinary. The store keeps them to one row
     * ({@link SecondBrainReviews#write}) and one paragraph ({@link SecondBrainReviews#fillText}),
     * but only after the second model call was paid for. This is what saves that call. In
     * memory, so it holds on one instance only; the store's rules are what hold across them.
     */
    private final Set<UUID> writingReviews = ConcurrentHashMap.newKeySet();

    /** The whole page. Reads only, in one transaction, and the snapshots once. */
    @Transactional(readOnly = true)
    public SecondBrainOverviewDTO overview(User user) {
        UUID userId = user.getId();
        LocalDate today = store.today(user);
        Set<SecondBrainSource> enabled = store.enabledSources(userId);
        // Two, so the newest review finds the intention of the week before it without a query.
        List<SecondBrainReviews.Stored> newest = reviews.newest(userId, 2);
        LocalDate closedWeek = SecondBrainWeek.lastClosedStart(today);
        SecondBrainSignals.Blocks blocks = signals.blocks(user, today, enabled, keptBefore(newest, closedWeek));
        return new SecondBrainOverviewDTO(
                store.insight(user),
                blocks.goalsAhead(),
                blocks.routine(),
                blocks.areas(),
                store.openQuestions(userId),
                store.facts(userId),
                store.sources(userId),
                llm.isConfigured(),
                notes.memory(userId),
                store.oldNote(userId),
                SecondBrainReviews.page(newest, 1).stream().findFirst().orElse(null),
                reviewDue(userId, closedWeek, newest, blocks.closedWeek()),
                blocks.weeks(),
                blocks.patterns(),
                blocks.drift(),
                notificationPreferences.secondBrainEmail(userId));
    }

    /**
     * What the newest review of a week before {@code week} kept for each open goal, out of
     * reviews already read. Null with none, and then no goal can be said to have moved.
     */
    private static Map<UUID, Double> keptBefore(List<SecondBrainReviews.Stored> newestFirst, LocalDate week) {
        return newestFirst.stream()
                .filter(review -> review.weekStart().isBefore(week))
                .findFirst()
                .map(review -> review.facts().goalValues())
                .orElse(null);
    }

    /**
     * Whether the page should ask for the last closed week's review to be written. Yes when
     * the week has something to say and no review, and when it has one whose paragraph is
     * missing and could be written now: the AI side is in use and the review is less than
     * {@link #REVIEW_TEXT_RETRY} old. {@link #writeReview} decides again for itself, so a page
     * acting on a stale answer costs one request and writes nothing twice.
     */
    private boolean reviewDue(UUID userId, LocalDate closedWeek, List<SecondBrainReviews.Stored> newest,
                              SecondBrainReviewFacts weekNow) {
        SecondBrainReviews.Stored stored = newest.stream()
                .filter(review -> review.weekStart().equals(closedWeek)).findFirst().orElse(null);
        if (stored == null) {
            return weekNow.hasSomethingToSay();
        }
        return paragraphMissing(userId, stored);
    }

    private boolean paragraphMissing(UUID userId, SecondBrainReviews.Stored review) {
        return review.text() == null
                && review.createdAt().isAfter(store.now().minus(REVIEW_TEXT_RETRY))
                && aiInUse(userId);
    }

    public List<SecondBrainSourceDTO> setSource(User user, SecondBrainSource source, boolean enabled) {
        return store.setSource(user.getId(), source, enabled);
    }

    public SecondBrainFactDTO createFact(User user, SecondBrainFactRequestDTO request) {
        return store.createFact(user.getId(), request.kind(), request.text());
    }

    public SecondBrainFactDTO editFact(User user, UUID factId, SecondBrainFactRequestDTO request) {
        return store.editFact(user.getId(), factId, request.kind(), request.text());
    }

    public void deleteFact(User user, UUID factId) {
        store.deleteFact(user.getId(), factId);
    }

    public SecondBrainNoteDTO editNote(User user, UUID noteId, SecondBrainNoteRequestDTO request) {
        return notes.edit(user.getId(), noteId, request.text());
    }

    public void deleteNote(User user, UUID noteId) {
        notes.delete(user.getId(), noteId);
    }

    public SecondBrainOldNoteResultDTO keepOldNoteLine(User user, SecondBrainOldNoteRequestDTO request) {
        return store.keepOldNoteLine(user.getId(), request.text());
    }

    public SecondBrainOldNoteResultDTO discardOldNoteLine(User user, SecondBrainOldNoteRequestDTO request) {
        return store.discardOldNoteLine(user.getId(), request.text());
    }

    public void deleteOldNote(User user) {
        store.deleteOldNote(user.getId());
    }

    /**
     * Tops the interview up and answers the OPEN questions.
     *
     * <p>What needs no model is written first ({@link SecondBrainStore#seed}): the questions
     * that were waiting, the seeds, the drift questions and the daily check-in. Then, when the
     * person has started the AI side of the page (see {@link #aiInUse}), there is room, and
     * none was written in the last six hours, the model is asked for follow-ups. A model that
     * fails costs nothing but a warning in the log: the person still gets the questions that
     * were already there.
     */
    public List<SecondBrainQuestionDTO> refill(User user) {
        UUID userId = user.getId();
        LocalDate today = store.today(user);
        // Read before the seed's transaction opens: drift is four weeks of snapshots, and the
        // seed holds the account's lock.
        RefillPlan plan = store.seed(user, signals.drift(user, today, store.enabledSources(userId)));

        if (plan.followUpRoom() > 0 && aiInUse(userId) && writingFollowUps.add(userId)) {
            try {
                String data = signals.promptData(user, today, plan.enabled(), store.facts(userId),
                        intentionForThisWeek(userId, today));
                List<String> questions = ai.followUps(
                        user, today, data, store.recentQuestions(userId), plan.followUpRoom());
                store.addFollowUps(userId, questions);
            } catch (RuntimeException e) {
                log.warn("Second Brain follow-up questions skipped for user {}: {}", userId, e.getMessage());
            } finally {
                writingFollowUps.remove(userId);
            }
        }
        return store.openQuestions(userId);
    }

    /**
     * Closes the question with the answer, then learns from it.
     *
     * <p>The close commits before the model is asked anything, so the answer is kept whatever
     * happens next and a double submit gets {@code SECOND_BRAIN_QUESTION_CLOSED} instead of a
     * second set of facts.
     *
     * <p>A profile question always leaves something: the model's split of the answer, or, with
     * no model in use or a failed call or an empty split, the answer itself cut to one fact. A
     * NEW_THING or DRIFT question always leaves a note on its thing the same way. A check-in or
     * a follow-up leaves only what the model judged lasting, which is often nothing.
     */
    public SecondBrainAnswerResultDTO answer(User user, UUID questionId, SecondBrainAnswerRequestDTO request) {
        UUID userId = user.getId();
        SecondBrainStore.Closed closed = store.answer(userId, questionId, request.answer());
        Learned learned = learn(user, closed);
        return new SecondBrainAnswerResultDTO(closed.question(),
                store.saveLearned(userId, learned.facts()),
                notes.saveLearned(userId, learned.notes()));
    }

    private Learned learn(User user, SecondBrainStore.Closed closed) {
        UUID userId = user.getId();
        SecondBrainQuestionDTO question = closed.question();
        SecondBrainFactKind profileKind = question.kind().factKind();
        // The thing a NEW_THING or DRIFT question asked about, read now. Null when it was
        // deleted since, and then there is nothing to file the answer under.
        SecondBrainSubject thing = question.kind().isAboutThing()
                ? notes.live(userId, closed.subjectType(), closed.subjectId()).orElse(null)
                : null;

        Learned learned = Learned.NOTHING;
        if (aiInUse(userId)) {
            try {
                List<SecondBrainFactDTO> known = store.facts(userId);
                LocalDate today = store.today(user);
                if (profileKind != null) {
                    learned = Learned.facts(ai.profileFacts(user, today, profileKind, question.text(),
                            question.answer(), known));
                } else if (thing != null) {
                    learned = question.kind() == SecondBrainQuestionKind.DRIFT
                            ? ai.drift(user, today, thing, question.text(), question.answer(), known)
                            : ai.newThing(user, today, thing, question.text(), question.answer(), known);
                } else if (!question.kind().isAboutThing()) {
                    learned = ai.lasting(user, today, question.text(), question.answer(), known,
                            notes.things(userId));
                }
            } catch (RuntimeException e) {
                log.warn("Second Brain could not read facts out of an answer for user {}: {}",
                        userId, e.getMessage());
            }
        }
        // Cut to size by the stores, like everything learned.
        if (profileKind != null && learned.facts().isEmpty()) {
            return Learned.facts(List.of(new LearnedFact(profileKind, question.answer())));
        }
        if (thing != null && learned.notes().isEmpty()) {
            return new Learned(learned.facts(),
                    List.of(new LearnedNote(thing.type(), thing.id(), question.answer())));
        }
        return learned;
    }

    /**
     * Whether this account's data may go to the model without the person pressing anything.
     *
     * <p>Only once they have asked for an overview. That request is made from a screen that
     * says the text goes to an external AI provider, so it is the moment the person agreed to
     * it. Until then the page works with no model at all: the starter questions and the
     * check-in need none, and an answer is kept as the person wrote it. The rule lives here,
     * on the server, so a client cannot start the AI side by accident, and a new client
     * cannot forget to ask.
     *
     * <p>It is also how the AI side is turned off again: {@link #turnAiOff} deletes the
     * overview, and from then on this answers false until the person asks for a new one.
     */
    private boolean aiInUse(UUID userId) {
        return llm.isConfigured() && store.hasInsight(userId);
    }

    public SecondBrainQuestionDTO skip(User user, UUID questionId) {
        return store.skip(user.getId(), questionId);
    }

    /**
     * Writes the overview again from the enabled sources and the profile.
     *
     * <p>Answers the stored overview, or "no overview" when this was a rewrite and the person
     * turned the AI side off while the model was writing.
     *
     * @throws BusinessException {@link ErrorKey#AI_UNAVAILABLE} with no model configured, or
     *                           when the model failed after its one retry
     */
    public SecondBrainInsightDTO refreshInsight(User user) {
        if (!llm.isConfigured()) {
            throw SecondBrainAi.unavailable();
        }
        UUID userId = user.getId();
        LocalDate today = store.today(user);
        // Read before the model is asked: a rewrite must not undo a "turn the AI off" that
        // arrives while it runs (see SecondBrainStore.saveInsight).
        boolean rewrite = store.hasInsight(userId);
        String data = signals.promptData(user, today, store.enabledSources(userId), store.facts(userId),
                        intentionForThisWeek(userId, today))
                + SecondBrainSignals.recentAnswers(store.recentAnswers(userId));
        SecondBrainAi.Overview overview = ai.insight(user, today, data);
        return store.saveInsight(userId, overview.verdict(), overview.text(), rewrite);
    }

    /**
     * Turns the AI side of the page off: deletes the overview, which is the one thing
     * {@link #aiInUse} looks at. After it nothing of the page goes to the model until the
     * person asks for a first overview again. The profile, the notes, the questions and the
     * stored reviews, their paragraphs included, stay: they are the person's, and they were
     * written before the switch. Turning off what is already off changes nothing.
     */
    public void turnAiOff(User user) {
        store.deleteInsight(user.getId());
    }

    // ---- the weekly review ----

    /**
     * Writes the last closed week's review when it is missing, or its paragraph when only that
     * is missing, and answers the review the week has afterwards. Empty when the week has
     * nothing to say, which the route answers as 204.
     *
     * <p>The numbers are always written, model or no model. The paragraph is written when the
     * AI side is in use, and a model that fails is not an error: the review is stored and
     * answered without one, and {@code reviewDue} lets the page ask again for a week.
     *
     * <p>The page calls this when it mounts and the coach pass calls it every morning. Not
     * {@code @Transactional}, for the reason on this class: the numbers commit before the
     * model is asked anything.
     */
    public Optional<SecondBrainWeeklyReviewDTO> writeReview(User user) {
        UUID userId = user.getId();
        LocalDate today = store.today(user);
        LocalDate week = SecondBrainWeek.lastClosedStart(today);

        SecondBrainReviews.Stored review = reviews.forWeek(userId, week).orElse(null);
        if (review != null && !paragraphMissing(userId, review)) {
            return Optional.of(reviews.dto(userId, review));
        }

        SecondBrainSignals.Blocks blocks = signals.blocks(user, today, store.enabledSources(userId),
                reviews.keptGoalValues(userId, week));
        if (review == null) {
            if (!blocks.closedWeek().hasSomethingToSay()) {
                return Optional.empty();
            }
            review = reviews.write(userId, week, blocks.closedWeek(), store.now());
        }

        if (paragraphMissing(userId, review) && writingReviews.add(userId)) {
            try {
                // The stored numbers, not this call's: when another request wrote the row
                // first, the paragraph has to describe the week the page shows.
                String data = signals.reviewData(user, today, review.weekEnd(), review.facts(), blocks,
                                store.facts(userId), reviews.intention(userId, week.minusWeeks(1)))
                        + SecondBrainSignals.recentAnswers(store.recentAnswers(userId));
                reviews.fillText(review.id(), ai.review(user, today, data));
            } catch (RuntimeException e) {
                log.warn("Second Brain weekly review for user {} kept without its paragraph: {}",
                        userId, e.getMessage());
            } finally {
                writingReviews.remove(userId);
            }
        }
        return reviews.forWeek(userId, week).map(stored -> reviews.dto(userId, stored));
    }

    /** The newest {@code limit} reviews, newest first. */
    public List<SecondBrainWeeklyReviewDTO> reviews(User user, int limit) {
        return reviews.list(user.getId(), limit);
    }

    public void markReviewSeen(User user, UUID reviewId) {
        reviews.markSeen(user.getId(), reviewId, store.now());
    }

    public SecondBrainWeeklyReviewDTO setReviewIntention(User user, UUID reviewId, String text) {
        return reviews.setIntention(user.getId(), reviewId, text,
                SecondBrainWeek.lastClosedStart(store.today(user)));
    }

    /**
     * What the person said they want from the current week: the intention on the review of the
     * last closed week. Null with none, and for the stretch between Monday and the moment that
     * review is written.
     */
    private String intentionForThisWeek(UUID userId, LocalDate today) {
        return reviews.intention(userId, SecondBrainWeek.lastClosedStart(today));
    }

    // ---- what the rest of Beyou reads ----

    /**
     * What the morning dialog says about Second Brain: the week of a review nobody has opened
     * yet, and what the person is drifting from. Null for an account that does not use the
     * page, and when there is neither.
     *
     * <p>The drift list is {@link SecondBrainSignals#drift}, the one the page shows.
     *
     * @param today the account's day the dialog is for
     */
    @Transactional(readOnly = true)
    public BriefingSecondBrain forBriefing(User user, LocalDate today) {
        UUID userId = user.getId();
        if (!store.usesSecondBrain(userId)) {
            return null;
        }
        List<SecondBrainDriftItemDTO> drift = signals.drift(user, today, store.enabledSources(userId));
        LocalDate unseenWeek = reviews.newest(userId, 1).stream()
                .filter(review -> review.seenAt() == null
                        && !today.isAfter(review.weekEnd().plusDays(BRIEFING_REVIEW_DAYS)))
                .map(SecondBrainReviews.Stored::weekStart)
                .findFirst().orElse(null);
        return unseenWeek == null && drift.isEmpty() ? null : new BriefingSecondBrain(unseenWeek, drift);
    }

    /**
     * The line the assistant's system prompt carries after the profile: what the person said
     * they want from this week, or an empty string with no intention. One line whatever they
     * typed ({@link SecondBrainData#inline}), labelled as their words.
     */
    @Transactional(readOnly = true)
    public String intentionForChat(User user) {
        String intention = SecondBrainData.inline(intentionForThisWeek(user.getId(), store.today(user)));
        return intention.isEmpty() ? "" : "- What the user said they want from this week: \"" + intention + "\"";
    }

    /**
     * The week as the assistant reads it with {@code readSecondBrainWeek}: the newest stored
     * review, the patterns and the drift list, each as plain lines, each saying so when it has
     * nothing. The same lines the Second Brain prompts are given ({@link SecondBrainLines}),
     * computed from the same switches, so a chat and the page cannot tell two stories.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> weekForAssistant(User user) {
        UUID userId = user.getId();
        LocalDate today = store.today(user);
        Set<SecondBrainSource> enabled = store.enabledSources(userId);
        List<SecondBrainReviews.Stored> newest = reviews.newest(userId, 2);
        SecondBrainSignals.Blocks blocks = signals.blocks(user, today, enabled,
                keptBefore(newest, SecondBrainWeek.lastClosedStart(today)));

        List<String> review = new ArrayList<>();
        if (newest.isEmpty()) {
            review.add("No weekly review yet. The first one is written once a week has closed with something in it.");
        } else {
            SecondBrainWeeklyReviewDTO latest = SecondBrainReviews.page(newest, 1).get(0);
            review.add("Week of " + latest.weekStart() + " to " + latest.weekEnd() + ".");
            review.addAll(SecondBrainLines.week(newest.get(0).facts()));
            if (latest.text() != null) {
                review.add("What the review says: " + latest.text());
            }
            if (latest.previousIntention() != null) {
                review.add("What the user wanted from that week: \"" + SecondBrainData.inline(latest.previousIntention()) + "\"");
            }
            if (latest.intention() != null) {
                review.add("What the user wants from the week after it: \"" + SecondBrainData.inline(latest.intention()) + "\"");
            }
        }

        List<String> patterns = SecondBrainLines.patterns(blocks.patterns());
        List<String> drift = SecondBrainLines.drift(blocks.drift());
        Map<String, Object> week = new LinkedHashMap<>();
        week.put("weeklyReview", review);
        week.put("patterns", patterns.isEmpty()
                ? List.of("No pattern stands out. One takes a few weeks of routine history to show.") : patterns);
        week.put("drift", drift.isEmpty() ? List.of("Nothing is drifting.") : drift);
        return week;
    }
}
