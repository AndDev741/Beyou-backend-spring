package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * The weekly reviews. Go through {@link SecondBrainReviews}: who may read a review, when one
 * may still be changed and how many are kept are its rules.
 */
@Repository
public interface SecondBrainWeeklyReviewRepository extends JpaRepository<SecondBrainWeeklyReview, UUID> {

    /**
     * The review, if it is this user's. Ownership is part of the lookup, so someone else's
     * review reads exactly like one that does not exist.
     */
    Optional<SecondBrainWeeklyReview> findByIdAndUserId(UUID id, UUID userId);

    Optional<SecondBrainWeeklyReview> findByUserIdAndWeekStart(UUID userId, LocalDate weekStart);

    /** The newest reviews first, by the week they close. */
    List<SecondBrainWeeklyReview> findByUserIdOrderByWeekStartDesc(UUID userId, Limit limit);

    /** Everything, for the account export, oldest first. */
    List<SecondBrainWeeklyReview> findByUserIdOrderByWeekStartAsc(UUID userId);

    /** The newest review of a week before {@code weekStart}: the one the next review compares goals with. */
    Optional<SecondBrainWeeklyReview> findFirstByUserIdAndWeekStartLessThanOrderByWeekStartDesc(
            UUID userId, LocalDate weekStart);

    /** Whether a later week has a review, which closes this one's intention. */
    boolean existsByUserIdAndWeekStartGreaterThan(UUID userId, LocalDate weekStart);

    /**
     * Writes the week's review unless the account already has one for that week, and never
     * raises on the collision.
     *
     * <p>Native {@code ON CONFLICT DO NOTHING}, the idea
     * {@code NotificationPreferencesRepository.insertDefaultsIfAbsent} uses. The page and the
     * coach pass can both find the week missing and both write it; a unique-key violation
     * raised inside a JPA transaction marks it rollback-only, so the loser could not even read
     * the winner's row. This way the loser writes nothing and reads it.
     *
     * @return 1 when this call wrote the row, 0 when the week already had one
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO second_brain_weekly_reviews (id, user_id, week_start, facts, created_at)
            VALUES (:id, :userId, :weekStart, :facts, :createdAt)
            ON CONFLICT (user_id, week_start) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("userId") UUID userId,
                       @Param("weekStart") LocalDate weekStart, @Param("facts") String facts,
                       @Param("createdAt") Instant createdAt);

    /**
     * Stores the paragraph on a review that has none yet. The condition is the guard: the model
     * is called with no transaction open, so a second call for the same week may land after the
     * first, and it then changes nothing instead of replacing a paragraph the person has read.
     *
     * @return 1 when the paragraph was stored, 0 when the review already had one or is gone
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SecondBrainWeeklyReview r set r.text = :text where r.id = :id and r.text is null")
    int fillText(@Param("id") UUID id, @Param("text") String text);

    /**
     * Marks the review seen, once. A later call finds {@code seenAt} set and changes nothing,
     * so the value stays the first time the person saw it.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SecondBrainWeeklyReview r set r.seenAt = :at "
            + "where r.id = :id and r.userId = :userId and r.seenAt is null")
    int markSeen(@Param("id") UUID id, @Param("userId") UUID userId, @Param("at") Instant at);

    /**
     * Sets or clears the intention, and nothing else. A statement and not a loaded row saved
     * back: a save writes every column as it was read, and would put back a missing paragraph
     * or an unseen mark over one that {@link #fillText} or {@link #markSeen} stored in between.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SecondBrainWeeklyReview r set r.intention = :intention where r.id = :id and r.userId = :userId")
    int setIntention(@Param("id") UUID id, @Param("userId") UUID userId, @Param("intention") String intention);

    /** Deletes every review of the account but its newest {@code keep}, by week. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            DELETE FROM second_brain_weekly_reviews
            WHERE user_id = :userId
              AND id NOT IN (
                  SELECT id FROM second_brain_weekly_reviews
                  WHERE user_id = :userId
                  ORDER BY week_start DESC
                  LIMIT :keep)
            """, nativeQuery = true)
    int deleteAllButNewest(@Param("userId") UUID userId, @Param("keep") int keep);
}
