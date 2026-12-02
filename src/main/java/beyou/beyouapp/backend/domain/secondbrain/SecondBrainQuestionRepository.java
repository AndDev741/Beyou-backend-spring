package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import jakarta.persistence.LockModeType;

@Repository
public interface SecondBrainQuestionRepository extends JpaRepository<SecondBrainQuestion, UUID> {

    /**
     * The question, if it is this user's, with the row locked until the transaction ends.
     * Answering and skipping take this, so a double submit closes the question once: the second
     * waits for the first to commit and then sees it closed.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from SecondBrainQuestion q where q.id = :id and q.userId = :userId")
    Optional<SecondBrainQuestion> lockByIdAndUserId(@Param("id") UUID id, @Param("userId") UUID userId);

    /** What the page shows: one status, oldest first. */
    List<SecondBrainQuestion> findByUserIdAndStatusOrderByCreatedAtAscIdAsc(
            UUID userId, SecondBrainQuestionStatus status);

    long countByUserIdAndStatus(UUID userId, SecondBrainQuestionStatus status);

    /** Whether this kind was ever asked, whatever became of it. The seed rule. */
    boolean existsByUserIdAndKind(UUID userId, SecondBrainQuestionKind kind);

    /** Whether this kind was asked since an instant. The daily check-in and the follow-up pause. */
    boolean existsByUserIdAndKindAndCreatedAtGreaterThanEqual(
            UUID userId, SecondBrainQuestionKind kind, Instant since);

    /**
     * The most recent questions outside one status, answered or not, so the model does not
     * repeat itself. Asked with WAITING: a question that was not shown yet was not asked yet.
     */
    List<SecondBrainQuestion> findByUserIdAndStatusNotOrderByCreatedAtDescIdAsc(
            UUID userId, SecondBrainQuestionStatus status, Limit limit);

    /** One kind in one status, oldest first. The open DRIFT questions, for the coach pass. */
    List<SecondBrainQuestion> findByUserIdAndKindAndStatusOrderByCreatedAtAscIdAsc(
            UUID userId, SecondBrainQuestionKind kind, SecondBrainQuestionStatus status);

    long countByUserIdAndKindAndStatus(UUID userId, SecondBrainQuestionKind kind, SecondBrainQuestionStatus status);

    /**
     * Whether the account has any question at all, which means it has opened the Second Brain
     * page. NEW_THING questions are only for those accounts.
     */
    boolean existsByUserId(UUID userId);

    /**
     * Whether a question of this kind was ever written about this thing, whatever became of
     * it, a WAITING one included. The "once per thing" rule of NEW_THING.
     */
    boolean existsByUserIdAndKindAndSubjectTypeAndSubjectId(
            UUID userId, SecondBrainQuestionKind kind, SecondBrainSubjectType subjectType, UUID subjectId);

    /**
     * Whether a question of this kind about this thing is in this status now. An open DRIFT
     * question blocks a second one about the same thing however old it is: a goal can stay
     * behind for longer than the cool-down, and the same sentence twice on the page says
     * nothing new.
     */
    boolean existsByUserIdAndKindAndSubjectTypeAndSubjectIdAndStatus(
            UUID userId, SecondBrainQuestionKind kind, SecondBrainSubjectType subjectType, UUID subjectId,
            SecondBrainQuestionStatus status);

    /** The same since an instant. The cool-down between two DRIFT questions about one thing. */
    boolean existsByUserIdAndKindAndSubjectTypeAndSubjectIdAndCreatedAtGreaterThanEqual(
            UUID userId, SecondBrainQuestionKind kind, SecondBrainSubjectType subjectType, UUID subjectId,
            Instant since);

    /**
     * The questions about a thing that is being deleted and that nobody answered: the OPEN
     * and the WAITING ones, NEW_THING and DRIFT alike. Answered and skipped ones stay: they
     * are part of what the person told Beyou.
     */
    @Modifying
    @Query("delete from SecondBrainQuestion q where q.userId = :userId "
            + "and q.status in (beyou.beyouapp.backend.domain.secondbrain.SecondBrainQuestionStatus.OPEN, "
            + "beyou.beyouapp.backend.domain.secondbrain.SecondBrainQuestionStatus.WAITING) "
            + "and q.subjectType = :type and q.subjectId = :thingId")
    int deleteUnansweredAbout(@Param("userId") UUID userId, @Param("type") SecondBrainSubjectType type,
                              @Param("thingId") UUID thingId);

    /** Everything, for the account export, oldest first. */
    List<SecondBrainQuestion> findByUserIdOrderByCreatedAtAscIdAsc(UUID userId);
}
