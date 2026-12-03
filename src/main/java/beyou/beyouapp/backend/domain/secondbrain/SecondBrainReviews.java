package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * Every read and write on the weekly reviews, each in a short transaction, beside
 * {@link SecondBrainStore} and {@link SecondBrainNotes} and for the same reason: the service
 * calls a model between writing a review's numbers and writing its paragraph, and must not hold
 * a transaction while it waits.
 *
 * <p>The rules that live here and nowhere else:
 * <ol>
 *   <li><b>One review per account per week.</b> The insert is {@code ON CONFLICT DO NOTHING}
 *       on the unique key, and whoever lost the race reads the winner's row.</li>
 *   <li><b>A review's numbers are written once.</b> Nothing here updates {@code facts}; a check
 *       made later for a day of that week does not rewrite a week the person already read.</li>
 *   <li><b>A paragraph is written once.</b> {@link #fillText} only fills an empty one.</li>
 *   <li><b>A review is only reachable by its owner.</b> Every lookup by id carries the owner's
 *       id, so someone else's review and a missing one get the same 404.</li>
 *   <li><b>An intention belongs to the newest review.</b> It is about the week ahead, and once
 *       a later week has its review that week is over.</li>
 *   <li><b>At most {@link SecondBrainWeeklyReview#MAX_PER_USER} reviews per account.</b></li>
 * </ol>
 *
 * <p>This class reads no clock. The caller passes the instant, from {@link SecondBrainStore#now},
 * so a review's {@code createdAt} and the account's "today" come from the same clock.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class SecondBrainReviews {

    private final SecondBrainWeeklyReviewRepository repository;
    /** Boot's own mapper (Jackson 3), which reads and writes dates as ISO text. */
    private final ObjectMapper objectMapper;

    /**
     * A stored review with its numbers read back.
     *
     * @param facts never null. A column this version cannot read comes back as
     *              {@link SecondBrainReviewFacts#NOTHING}
     */
    public record Stored(UUID id, LocalDate weekStart, SecondBrainReviewFacts facts, String text,
                         String intention, Instant seenAt, Instant createdAt) {

        public LocalDate weekEnd() {
            return SecondBrainWeek.endOf(weekStart);
        }
    }

    // ---- reads ----

    @Transactional(readOnly = true)
    public Optional<Stored> forWeek(UUID userId, LocalDate weekStart) {
        return repository.findByUserIdAndWeekStart(userId, weekStart).map(this::stored);
    }

    /** The newest {@code count} reviews, newest week first. */
    @Transactional(readOnly = true)
    public List<Stored> newest(UUID userId, int count) {
        return repository.findByUserIdOrderByWeekStartDesc(userId, Limit.of(count)).stream()
                .map(this::stored).toList();
    }

    /**
     * What the newest review of a week before {@code weekStart} kept for each open goal, or
     * null when there is no such review or it was written with GOALS off. Null means no goal
     * can be said to have moved.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Double> keptGoalValues(UUID userId, LocalDate weekStart) {
        return repository.findFirstByUserIdAndWeekStartLessThanOrderByWeekStartDesc(userId, weekStart)
                .map(row -> stored(row).facts().goalValues())
                .orElse(null);
    }

    /** What the person said they want from the week after {@code weekStart}'s, or null with none. */
    @Transactional(readOnly = true)
    public String intention(UUID userId, LocalDate weekStart) {
        return repository.findByUserIdAndWeekStart(userId, weekStart)
                .map(SecondBrainWeeklyReview::getIntention)
                .orElse(null);
    }

    /** The newest {@code limit} reviews as the page reads them, newest first. */
    @Transactional(readOnly = true)
    public List<SecondBrainWeeklyReviewDTO> list(UUID userId, int limit) {
        // The controller bounds the limit; bounding it here too keeps the sum safe for any caller.
        int capped = Math.max(1, Math.min(limit, SecondBrainWeeklyReview.MAX_PER_USER));
        // One more than asked for, so the oldest one returned still finds the week before it.
        return page(newest(userId, capped + 1), capped);
    }

    /** Every review, oldest first, for the account export. */
    @Transactional(readOnly = true)
    public List<SecondBrainWeeklyReviewDTO> exportForUser(UUID userId) {
        List<Stored> newestFirst = new ArrayList<>(repository.findByUserIdOrderByWeekStartAsc(userId).stream()
                .map(this::stored).toList()).reversed();
        return page(newestFirst, newestFirst.size()).reversed();
    }

    /**
     * The first {@code limit} of a newest-first list as DTOs. Each one's
     * {@code previousIntention} comes from the row after it when that row is the week right
     * before, so a list costs no query per review.
     */
    public static List<SecondBrainWeeklyReviewDTO> page(List<Stored> newestFirst, int limit) {
        List<SecondBrainWeeklyReviewDTO> page = new ArrayList<>();
        for (int i = 0; i < newestFirst.size() && i < limit; i++) {
            Stored review = newestFirst.get(i);
            Stored before = i + 1 < newestFirst.size() ? newestFirst.get(i + 1) : null;
            boolean weekBefore = before != null && before.weekStart().equals(review.weekStart().minusWeeks(1));
            page.add(toDTO(review, weekBefore ? before.intention() : null));
        }
        return page;
    }

    /** One review as the page reads it, with the intention of the week before looked up. */
    @Transactional(readOnly = true)
    public SecondBrainWeeklyReviewDTO dto(UUID userId, Stored review) {
        return toDTO(review, intention(userId, review.weekStart().minusWeeks(1)));
    }

    // ---- writes ----

    /**
     * Stores the week's numbers unless the week already has a review, and answers the review
     * the week has afterwards: this call's, or the one that got there first.
     *
     * @param at when the review is written, from the store's clock
     */
    @Transactional
    public Stored write(UUID userId, LocalDate weekStart, SecondBrainReviewFacts facts, Instant at) {
        int written = repository.insertIfAbsent(UUID.randomUUID(), userId, weekStart,
                objectMapper.writeValueAsString(facts), at);
        if (written > 0) {
            repository.deleteAllButNewest(userId, SecondBrainWeeklyReview.MAX_PER_USER);
        }
        return forWeek(userId, weekStart).orElseThrow(() ->
                new IllegalStateException("The weekly review for " + weekStart + " vanished while it was written"));
    }

    /**
     * Stores the paragraph on a review that has none. A review that already has one, or that
     * was deleted with its account while the model was writing, is left as it is.
     */
    @Transactional
    public void fillText(UUID reviewId, String text) {
        repository.fillText(reviewId, SecondBrainStore.truncate(text.strip(), SecondBrainWeeklyReview.TEXT_MAX));
    }

    /**
     * Records the first time the person saw the review. Later calls change nothing.
     *
     * @throws BusinessException {@link ErrorKey#SECOND_BRAIN_REVIEW_NOT_FOUND} when it is not the caller's
     */
    @Transactional
    public void markSeen(UUID userId, UUID reviewId, Instant at) {
        owned(userId, reviewId);
        repository.markSeen(reviewId, userId, at);
    }

    /**
     * Sets what the person wants from the week ahead. Blank clears it.
     *
     * <p>Only the review of the last closed week takes one, because "the week ahead" of any
     * older review is a week that already ended. That covers the first visit of a Monday too:
     * until the new review is written the newest one on record is last week's, and an
     * intention saved on it would be read back as what the person wanted from a week that is
     * over, and would never reach the week they meant.
     *
     * @param lastClosedWeek the Monday of the last closed week on the account's calendar
     * @throws BusinessException {@link ErrorKey#SECOND_BRAIN_REVIEW_NOT_FOUND} when it is not
     *                           the caller's; {@link ErrorKey#SECOND_BRAIN_REVIEW_CLOSED} when
     *                           the review is of an earlier week, or a later week already has one
     */
    @Transactional
    public SecondBrainWeeklyReviewDTO setIntention(UUID userId, UUID reviewId, String text, LocalDate lastClosedWeek) {
        SecondBrainWeeklyReview review = owned(userId, reviewId);
        if (!review.getWeekStart().equals(lastClosedWeek)
                || repository.existsByUserIdAndWeekStartGreaterThan(userId, review.getWeekStart())) {
            throw new BusinessException(ErrorKey.SECOND_BRAIN_REVIEW_CLOSED,
                    "This review's week ahead is over");
        }
        String cut = text == null ? ""
                : SecondBrainStore.truncate(text.strip(), SecondBrainWeeklyReview.INTENTION_MAX);
        repository.setIntention(reviewId, userId, cut.isEmpty() ? null : cut);
        return dto(userId, stored(owned(userId, reviewId)));
    }

    // ---- shared ----

    private SecondBrainWeeklyReview owned(UUID userId, UUID reviewId) {
        return repository.findByIdAndUserId(reviewId, userId).orElseThrow(() ->
                new BusinessException(ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND, "Weekly review not found"));
    }

    private Stored stored(SecondBrainWeeklyReview row) {
        return new Stored(row.getId(), row.getWeekStart(), facts(row), row.getText(), row.getIntention(),
                row.getSeenAt(), row.getCreatedAt());
    }

    /**
     * The numbers a review kept. An unreadable column degrades to an empty review instead of
     * failing the page: the paragraph, the intention and the week's dates are still worth
     * showing. The WARN is the alert, since it means something wrote a shape this cannot read.
     */
    private SecondBrainReviewFacts facts(SecondBrainWeeklyReview row) {
        try {
            SecondBrainReviewFacts facts = objectMapper.readValue(row.getFacts(), SecondBrainReviewFacts.class);
            return facts == null ? SecondBrainReviewFacts.NOTHING : facts;
        } catch (RuntimeException e) {
            log.warn("Unreadable facts on weekly review {}, serving it without numbers: {}",
                    row.getId(), e.getMessage());
            return SecondBrainReviewFacts.NOTHING;
        }
    }

    private static SecondBrainWeeklyReviewDTO toDTO(Stored review, String previousIntention) {
        SecondBrainReviewFacts facts = review.facts();
        return new SecondBrainWeeklyReviewDTO(review.id(), review.weekStart(), review.weekEnd(),
                facts.routine(), facts.goals(), facts.areas() == null ? List.of() : facts.areas(), facts.mood(),
                review.text(), review.intention(), previousIntention, review.seenAt(), review.createdAt());
    }
}
