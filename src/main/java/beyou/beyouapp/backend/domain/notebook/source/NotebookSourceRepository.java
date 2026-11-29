package beyou.beyouapp.backend.domain.notebook.source;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface NotebookSourceRepository extends JpaRepository<NotebookSource, UUID> {

    List<NotebookSource> findByPageIdInOrderByCreatedAtAsc(Collection<UUID> pageIds);

    long countByPageId(UUID pageId);

    List<NotebookSource> findByUserIdOrderByCreatedAtAsc(UUID userId);

    /** Sources per page for every page the user has: [pageId, count]. */
    @Query("select s.pageId, count(s) from NotebookSource s where s.user.id = :userId group by s.pageId")
    List<Object[]> countByPage(@Param("userId") UUID userId);

    /**
     * Sources a restart left half-read with no stored file. Their bytes died with the process (a
     * link's fetch, or a PDF added before V48), so they cannot be resumed; they are marked FAILED
     * and the person adds them again. Those WITH a file are resumed instead, see
     * {@link #findInterruptedWithFile()}.
     */
    @Modifying
    @Query("update NotebookSource s set s.status = beyou.beyouapp.backend.domain.notebook.source"
            + ".NotebookSourceStatus.FAILED, s.errorKey = :errorKey, s.updatedAt = :now "
            + "where s.status in (beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.PENDING, "
            + "beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.READING) and s.fileSize is null")
    int failInterrupted(@Param("errorKey") String errorKey, @Param("now") Instant now);

    /** Half-read sources that have a stored file: [sourceId, userId]. The boot sweep resumes them. */
    @Query("select s.id, s.user.id from NotebookSource s where s.status in ("
            + "beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.PENDING, "
            + "beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.READING) and s.fileSize is not null")
    List<Object[]> findInterruptedWithFile();

    /** Bytes of stored books on one account, for the 1 GB quota. */
    @Query("select coalesce(sum(s.fileSize), 0) from NotebookSource s where s.user.id = :userId")
    long sumFileSize(@Param("userId") UUID userId);

    /**
     * Where the person is in the book. Its own UPDATE of two columns, never a load and save of
     * the entity: ingestion writes status and progress to the same row from its own thread, and a
     * whole-row write from either side would put the other's columns back.
     */
    @Modifying
    @Query("update NotebookSource s set s.readingPage = :page, s.readingUpdatedAt = :now where s.id = :id")
    int saveReadingPage(@Param("id") UUID id, @Param("page") int page, @Param("now") Instant now);

    /**
     * A stored file attached to the source (new or replaced), and the source queued to be
     * completed from it. Targeted for the same reason as {@link #saveReadingPage}.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update NotebookSource s set s.fileSize = :size, s.fileSha256 = :sha256, "
            + "s.status = beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.PENDING, "
            + "s.progress = 0, s.errorKey = null, s.updatedAt = :now where s.id = :id")
    int attachFile(@Param("id") UUID id, @Param("size") long size, @Param("sha256") String sha256,
            @Param("now") Instant now);

    /** Queued to be completed again from its stored file. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update NotebookSource s set "
            + "s.status = beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.PENDING, "
            + "s.progress = 0, s.errorKey = null, s.updatedAt = :now where s.id = :id")
    int requeue(@Param("id") UUID id, @Param("now") Instant now);

    /** The stored file could not be put in place: the row says it has none, and why it failed. */
    @Modifying
    @Query("update NotebookSource s set s.fileSize = null, s.fileSha256 = null, "
            + "s.status = beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus.FAILED, "
            + "s.errorKey = :errorKey, s.updatedAt = :now where s.id = :id")
    int fileLost(@Param("id") UUID id, @Param("errorKey") String errorKey, @Param("now") Instant now);

    /** Which of these ids still have a row. The orphan sweep deletes the files of the others. */
    @Query("select s.id from NotebookSource s where s.id in :ids")
    List<UUID> findExistingIds(@Param("ids") Collection<UUID> ids);
}
