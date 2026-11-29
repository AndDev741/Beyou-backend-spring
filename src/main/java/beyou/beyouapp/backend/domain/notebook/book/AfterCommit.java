package beyou.beyouapp.backend.domain.notebook.book;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs file work once the row it belongs to has committed, or at once when there is no
 * transaction. A book is promoted only after its row exists for good, and deleted only after its
 * row is gone for good, so a rollback never leaves a row pointing at nothing or a file nobody owns.
 *
 * <p>Do not call {@link #run} from inside another afterCommit callback: a synchronization
 * registered there is never invoked. Work that must follow a promote is called directly.
 */
public final class AfterCommit {

    private AfterCommit() {}

    public static void run(Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    work.run();
                }
            });
        } else {
            work.run();
        }
    }
}
