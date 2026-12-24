package beyou.beyouapp.backend.domain.notebook.book;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Where the books of the reader live: one PDF per source, named by the owner's and the source's
 * UUIDs and never by anything the upload said about itself.
 *
 * <p>An interface so the local disk can become object storage when there is more than one node
 * (the 2026-10-18 scaling audit already lists uploads as the first thing to move). Only the local
 * implementation exists today, {@link LocalBookFileStore}.
 *
 * <p>Writing is two steps on purpose. {@link #writeTemp} copies the upload somewhere private while
 * the request is still deciding whether to keep it; {@link #promote} moves it into place after the
 * row that owns it has committed. A refused upload or a rolled-back row therefore never leaves a
 * book behind, and no book is ever visible before its row.
 */
public interface BookFileStore {

    /** An upload copied to a private temporary file, with what was learned while copying it. */
    record TempFile(Path path, long size, String sha256) {
    }

    /** A stored book found on disk, for the orphan sweep. */
    record StoredBook(UUID userId, UUID sourceId) {
    }

    /**
     * Copies {@code in} to a new temporary file, computing its size and SHA-256 on the way.
     * Never holds the content in memory: a book can be 60 MB and the heap is 384 MiB.
     */
    TempFile writeTemp(InputStream in);

    /** Moves the temporary file into its place, replacing any book already stored for the source. */
    void promote(TempFile temp, UUID userId, UUID sourceId);

    /** Removes a temporary file that will not be promoted. Best effort, never throws. */
    void discard(TempFile temp);

    /** Where the source's book is (or would be). */
    Path path(UUID userId, UUID sourceId);

    boolean exists(UUID userId, UUID sourceId);

    /** Removes one book. Best effort, never throws; true when nothing of it remains. */
    boolean delete(UUID userId, UUID sourceId);

    /** Removes every book of one account, directory included. Best effort, never throws. */
    boolean deleteAll(UUID userId);

    /** Every book on disk. */
    List<StoredBook> list();

    /** Removes temporary files older than {@code age}; returns how many went. */
    int deleteTempOlderThan(Duration age);
}
