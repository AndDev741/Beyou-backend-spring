package beyou.beyouapp.backend.domain.routine.snapshot;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoutineSnapshotRepository extends JpaRepository<RoutineSnapshot, UUID> {
    Optional<RoutineSnapshot> findByRoutineIdAndSnapshotDate(UUID routineId, LocalDate snapshotDate);

    // All of a user's snapshots for one day, in a single query. Backed by
    // idx_snapshot_user_routine_date; @EntityGraph eager-loads checks to avoid N+1.
    @EntityGraph(attributePaths = "checks")
    List<RoutineSnapshot> findAllByUserIdAndSnapshotDate(UUID userId, LocalDate snapshotDate);

    /**
     * Every snapshot of a user across a range of days, checks loaded.
     *
     * <p>Exists for the Daily Briefing, which asks about the whole retroactive window at
     * once ({@code RoutineSnapshotScheduler.MAX_BACKFILL_DAYS}). Calling the single-day
     * method seven times would be seven round trips to answer one question, on the request
     * that opens the dashboard.
     */
    @EntityGraph(attributePaths = "checks")
    List<RoutineSnapshot> findAllByUserIdAndSnapshotDateBetweenOrderBySnapshotDateAsc(
            UUID userId, LocalDate from, LocalDate to);

    /**
     * The id and the day of every snapshot of a user across a range, oldest first, as
     * {@code [UUID, LocalDate]} rows. No {@code structure_json}, which is the heavy column.
     *
     * <p>With {@link #findChecksByUserIdAndSnapshotDateBetween} this is the narrow way to read
     * a long range. The entity read above joins the checks to their snapshot, so every check
     * row carries its snapshot's structure along: measured on a real account with 25 items a
     * day, nine weeks came to 11 MB a read. Second Brain reads that range on every page visit
     * and needs only the day and the checks.
     */
    @Query("""
            SELECT rs.id, rs.snapshotDate FROM RoutineSnapshot rs
            WHERE rs.user.id = :userId AND rs.snapshotDate BETWEEN :from AND :to
            ORDER BY rs.snapshotDate ASC, rs.id ASC
            """)
    List<Object[]> findDaysByUserIdAndSnapshotDateBetween(
            @Param("userId") UUID userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * Every check of a user's snapshots across a range, as {@code [SnapshotCheck, UUID]} rows:
     * the check and the id of the snapshot it belongs to. The snapshot itself is not loaded,
     * and the id comes from the check's own foreign key.
     */
    @Query("""
            SELECT c, c.snapshot.id FROM SnapshotCheck c
            WHERE c.snapshot.id IN (
                SELECT rs.id FROM RoutineSnapshot rs
                WHERE rs.user.id = :userId AND rs.snapshotDate BETWEEN :from AND :to)
            """)
    List<Object[]> findChecksByUserIdAndSnapshotDateBetween(
            @Param("userId") UUID userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("SELECT rs.snapshotDate FROM RoutineSnapshot rs WHERE rs.routine.id = :routineId AND rs.snapshotDate BETWEEN :startDate AND :endDate ORDER BY rs.snapshotDate")
    List<LocalDate> findSnapshotDatesByRoutineIdAndMonth(@Param("routineId") UUID routineId, @Param("startDate") LocalDate startDate, @Param("endDate") LocalDate endDate);

    @Query("SELECT MAX(rs.snapshotDate) FROM RoutineSnapshot rs WHERE rs.routine.id = :routineId")
    Optional<LocalDate> findLatestSnapshotDateByRoutineId(@Param("routineId") UUID routineId);

    List<RoutineSnapshot> findAllByRoutineId(UUID routineId);

    boolean existsByUserIdAndSnapshotDateAndCompletedTrue(UUID userId, LocalDate snapshotDate);
}
