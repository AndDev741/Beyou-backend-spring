package beyou.beyouapp.backend.domain.connections.approval;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AgentApprovalRepository extends JpaRepository<AgentApproval, UUID> {

    Optional<AgentApproval> findByIdAndUserId(UUID id, UUID userId);

    List<AgentApproval> findByUserIdAndStatusOrderByCreatedAtAsc(UUID userId, ApprovalStatus status);

    /**
     * Closed proposals, newest ending first. A proposal ends when it is answered; one nobody
     * answered ends at its expiry, which is the only moment an expired row has. Counting from
     * the day it was made would hide an event proposed weeks ahead the moment it is approved.
     */
    @Query("select a from AgentApproval a where a.userId = :userId and a.status <> :pending "
            + "and coalesce(a.decidedAt, a.expiresAt) > :since "
            + "order by coalesce(a.decidedAt, a.expiresAt) desc")
    List<AgentApproval> findClosedSince(@Param("userId") UUID userId, @Param("pending") ApprovalStatus pending,
            @Param("since") Instant since, Pageable page);

    long countByUserIdAndStatus(UUID userId, ApprovalStatus status);

    /** For the data export. */
    List<AgentApproval> findByUserIdOrderByCreatedAtAsc(UUID userId);

    /**
     * Takes a pending proposal for execution. One row means this request is the one that runs
     * the action; zero means somebody else already answered.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.decidedAt = :now, a.errorKey = null "
            + "where a.id = :id and a.userId = :userId and a.status = :pending and a.decidedAt is null")
    int claim(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now,
            @Param("pending") ApprovalStatus pending);

    /** Gives a claimed proposal back when nothing was done, with the reason it could not run. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.decidedAt = null, a.errorKey = :errorKey "
            + "where a.id = :id and a.status = :pending")
    int release(@Param("id") UUID id, @Param("errorKey") String errorKey, @Param("pending") ApprovalStatus pending);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.status = :status, a.link = :link, a.errorKey = :errorKey "
            + "where a.id = :id and a.status = :pending")
    int finish(@Param("id") UUID id, @Param("status") ApprovalStatus status, @Param("link") String link,
            @Param("errorKey") String errorKey, @Param("pending") ApprovalStatus pending);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.status = :rejected, a.decidedAt = :now "
            + "where a.id = :id and a.userId = :userId and a.status = :pending and a.decidedAt is null")
    int reject(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now,
            @Param("rejected") ApprovalStatus rejected, @Param("pending") ApprovalStatus pending);

    /** Proposals nobody answered in time. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.status = :expired "
            + "where a.userId = :userId and a.status = :pending and a.decidedAt is null and a.expiresAt < :now")
    int expire(@Param("userId") UUID userId, @Param("now") Instant now,
            @Param("expired") ApprovalStatus expired, @Param("pending") ApprovalStatus pending);

    /**
     * Proposals claimed long ago and never finished: the server stopped between the claim and
     * the answer. Whether the action ran is unknown, so they close as failed and are not retried.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.status = :failed, a.errorKey = :errorKey "
            + "where a.userId = :userId and a.status = :pending and a.decidedAt < :before")
    int failStuck(@Param("userId") UUID userId, @Param("before") Instant before,
            @Param("errorKey") String errorKey, @Param("failed") ApprovalStatus failed,
            @Param("pending") ApprovalStatus pending);

    /** The same for one kind, so each closes with the error of the app it was meant for. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.status = :failed, a.errorKey = :errorKey "
            + "where a.userId = :userId and a.kind = :kind and a.status = :pending and a.decidedAt < :before")
    int failStuckOfKind(@Param("userId") UUID userId, @Param("kind") ApprovalKind kind,
            @Param("before") Instant before, @Param("errorKey") String errorKey,
            @Param("failed") ApprovalStatus failed, @Param("pending") ApprovalStatus pending);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("delete from AgentApproval a where a.userId = :userId and a.status <> :pending "
            + "and coalesce(a.decidedAt, a.expiresAt) < :before")
    int deleteClosedBefore(@Param("userId") UUID userId, @Param("before") Instant before,
            @Param("pending") ApprovalStatus pending);

    /** Proposals a person can still answer: open, not being run right now and not past their time. */
    @Query("select count(a) from AgentApproval a where a.userId = :userId and a.status = :pending "
            + "and a.decidedAt is null and a.expiresAt > :now")
    long countWaiting(@Param("userId") UUID userId, @Param("pending") ApprovalStatus pending,
            @Param("now") Instant now);

    /** The last time a phone notification about this account's proposals went out, or null. */
    @Query("select max(a.pushSentAt) from AgentApproval a where a.userId = :userId")
    Instant lastPush(@Param("userId") UUID userId);

    /**
     * Marks the waiting proposals no notification has counted yet, made at or before a moment.
     * The update is the claim: of two reminder runs, one gets a count above zero and sends.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.pushSentAt = :now where a.userId = :userId and a.status = :pending "
            + "and a.decidedAt is null and a.pushSentAt is null and a.createdAt <= :madeBy and a.expiresAt > :now")
    int markPushed(@Param("userId") UUID userId, @Param("pending") ApprovalStatus pending,
            @Param("madeBy") Instant madeBy, @Param("now") Instant now);

    /** The proposals a note brought with it, which that note's own notification counts. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentApproval a set a.pushSentAt = :now where a.userId = :userId and a.id in :ids "
            + "and a.pushSentAt is null")
    int markPushedByIds(@Param("userId") UUID userId, @Param("ids") java.util.Collection<UUID> ids,
            @Param("now") Instant now);
}
