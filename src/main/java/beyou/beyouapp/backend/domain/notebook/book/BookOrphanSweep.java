package beyou.beyouapp.backend.domain.notebook.book;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Removes books whose source row is gone, and uploads abandoned half way.
 *
 * <p>A source deleted through the service takes its file after the commit, and account deletion
 * purges the user's directory. Deleting a PAGE does neither: its sources go with it by
 * {@code ON DELETE CASCADE}, in SQL, where no Java code sees them. Rather than walking every
 * subtree delete for PDFs, this asks once a day which files no longer have a row. A file is only
 * ever written after its row committed, so a file without a row is always a leftover.
 *
 * <p>Temporary uploads older than an hour are leftovers too: a request that died between the copy
 * and its commit (a pod killed mid-upload) never got to discard its own.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BookOrphanSweep {

    static final Duration TEMP_MAX_AGE = Duration.ofHours(1);
    /** Ids asked about per query, to keep the IN list a sane size. */
    private static final int BATCH = 500;

    private final BookFileStore files;
    private final NotebookSourceRepository sourceRepository;

    /** Daily at 04:40 server time, away from the other night jobs. */
    @Scheduled(cron = "0 40 4 * * *")
    public void sweep() {
        try {
            int orphans = deleteOrphans();
            int temps = files.deleteTempOlderThan(TEMP_MAX_AGE);
            if (orphans > 0 || temps > 0) {
                log.info("Book sweep removed {} orphaned book(s) and {} abandoned upload(s)", orphans, temps);
            }
        } catch (RuntimeException failed) {
            // A sweep that fails tonight runs again tomorrow; it must never take a thread down.
            log.warn("Book sweep failed", failed);
        }
    }

    /** Deletes every stored book whose source row no longer exists; returns how many went. */
    public int deleteOrphans() {
        List<BookFileStore.StoredBook> stored = files.list();
        int deleted = 0;
        for (int from = 0; from < stored.size(); from += BATCH) {
            List<BookFileStore.StoredBook> slice = stored.subList(from, Math.min(stored.size(), from + BATCH));
            Set<UUID> existing = new HashSet<>(sourceRepository.findExistingIds(
                    slice.stream().map(BookFileStore.StoredBook::sourceId).toList()));
            for (BookFileStore.StoredBook book : slice) {
                if (!existing.contains(book.sourceId()) && files.delete(book.userId(), book.sourceId())) {
                    deleted++;
                }
            }
        }
        return deleted;
    }
}
