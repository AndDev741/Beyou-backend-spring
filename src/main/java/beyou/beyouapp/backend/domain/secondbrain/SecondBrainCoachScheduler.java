package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.monitoring.SecondBrainCoachHeartbeat;
import beyou.beyouapp.backend.monitoring.UserContextLogFilter;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The daily Second Brain pass: once a day per timezone, in the morning where the person lives,
 * every account that uses the page gets its week's review written, its drift questions asked
 * and, when it asked for mail, at most one mail ({@link SecondBrainCoachService}).
 *
 * <p>The shape of {@code EngagementNudgeScheduler}, deliberately: an hourly cron that reads the
 * distinct timezones and acts on the ones where the local hour matches. It exists because step
 * 3 has to work for somebody who does not open the page. Without it a review is only written
 * when the page asks, and a person who drifted away from the app is the one who never does.
 *
 * <p><b>On by default, unlike the nudges.</b> {@code engagement.enabled} is off until the
 * privacy policy describes its mail, because that mail goes to everybody. Nothing here is
 * mailed to an account that did not turn it on, so there is no ordering for a flag to protect:
 * {@code second-brain.coach.enabled} is a kill switch for an incident. With it off the page
 * still works in full, since everything the pass writes the page also writes on a visit.
 *
 * <p>A model call can sit in the pass, one account at a time and bounded by
 * {@code SecondBrainAi.SIDE_CALL_BUDGET} each. That is why it runs at minute 15, clear of the
 * nudge pass at minute 30, and why it must not be given a transaction.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class SecondBrainCoachScheduler {

    private final UserRepository userRepository;
    private final SecondBrainCoachService coach;
    private final SecondBrainCoachHeartbeat heartbeat;

    @Value("${second-brain.coach.enabled:true}")
    private boolean enabled;

    /**
     * The local hour the pass runs at. Morning, so the week's closing is there when a person
     * starts their Monday, and a question about a habit arrives with the day still ahead to
     * act on it. Clear of the snapshot job's hours (0, and the 2 to 3 grace window), which have
     * to finish first: the pass reads the snapshots they write.
     */
    @Value("${second-brain.coach.local-hour:8}")
    private int localHour;

    /**
     * The clock the hour gate reads. Not a constructor parameter, matching
     * {@code EngagementNudgeScheduler}: there is no bean for it, and tests replace it the same
     * way. What day it is for an account is not decided here but by the store's clock.
     */
    private Clock clock = Clock.systemDefaultZone();

    @Scheduled(cron = "0 15 * * * *")
    public void runDuePasses() {
        if (!enabled) {
            return;
        }

        log.info("Starting Second Brain coach cycle");
        int considered = 0;
        int reviews = 0;
        int questions = 0;
        int mails = 0;

        for (String timezone : userRepository.findDistinctTimezones()) {
            try {
                ZoneId zone = ZoneId.of(timezone);
                if (ZonedDateTime.now(clock.withZone(zone)).getHour() != localHour) {
                    continue;
                }

                List<User> users = userRepository.findAllByTimezone(timezone);
                log.info("Coach hour reached for timezone {}, considering {} accounts", timezone, users.size());

                for (User user : users) {
                    considered++;
                    try {
                        // On the scheduler's thread there is no request, so the user id the log
                        // lines carry is set by hand, as the briefing's narration pool does.
                        SecondBrainCoachService.Outcome outcome =
                                UserContextLogFilter.withUserId(user.getId(), () -> coach.considerAccount(user));
                        reviews += outcome.reviewWritten() ? 1 : 0;
                        questions += outcome.questionsAsked();
                        mails += outcome.mailed() == null ? 0 : 1;
                    } catch (Exception e) {
                        // One account's failure must not end the pass. Same posture as the
                        // nudge and snapshot jobs: the ERROR log is the alert.
                        log.error("Second Brain coach pass failed for user {}", user.getId(), e);
                    }
                }
            } catch (Exception e) {
                // An unparseable timezone on one account must not blind the operator to
                // whether the job itself is alive.
                log.error("Second Brain coach pass failed for timezone {}", timezone, e);
            }
        }

        log.info("Second Brain coach cycle finished: {} considered, {} reviews written, {} questions asked, {} mailed",
                considered, reviews, questions, mails);

        // Fail-open, after the work: the collector alerts on the ABSENCE of this, so a job
        // that stopped firing is visible.
        heartbeat.signalCycleCompleted();
    }

    /** Test seam, mirroring {@code EngagementNudgeScheduler}. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Test seam: the flag is read from configuration in every real deployment. */
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void setLocalHour(int localHour) {
        this.localHour = localHour;
    }
}
