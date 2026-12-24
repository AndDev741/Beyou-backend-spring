package beyou.beyouapp.backend.notification.push;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Every ten minutes, tells the phones of accounts whose proposals have been waiting.
 *
 * <p>Minute 2 and every tenth after it, clear of the hourly jobs at 15, 30 and 45. Two
 * replicas would both run it, and {@link PushService#remind} lets only one of them send: the
 * proposals are marked before the notification leaves.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PushReminderScheduler {

    private final PushService push;

    /** Off in the test and e2e profiles, which call {@link PushService#remind} themselves. */
    @Value("${push.reminder.enabled:true}")
    private boolean enabled;

    @Scheduled(cron = "0 2/10 * * * *")
    public void remind() {
        if (!enabled || !push.available()) {
            return;
        }
        try {
            int told = push.remind();
            if (told > 0) {
                log.info("{} accounts were reminded on their phone of proposals that wait", told);
            }
        } catch (RuntimeException e) {
            log.error("The push reminder run failed", e);
        }
    }
}
