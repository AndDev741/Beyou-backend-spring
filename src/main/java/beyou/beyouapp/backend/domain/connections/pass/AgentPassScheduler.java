package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.monitoring.UserContextLogFilter;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs the assistant's own pass once a day for every account that switched it on, in the
 * morning where the person lives.
 *
 * <p>An hourly cron, like {@code SecondBrainCoachScheduler}, but it starts from the accounts
 * that opted in instead of from the timezones: the list is short, and an account nobody
 * switched on costs nothing. Minute 45, clear of the coach pass at 15 and the nudges at 30.
 * Local hour 7, an hour before the coach pass, so a note about the day is there when the day
 * starts.
 *
 * <p>{@code agent.pass.enabled} is a kill switch for an incident. With it off, "Run now" on
 * the page still works. Running two replicas would run each account's pass twice in the same
 * minute; {@link AgentProactive#getLastRunDay} narrows that window and does not close it, the
 * same standing the other schedulers have.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AgentPassScheduler {

    private final AgentProactiveRepository proactive;
    private final UserRepository userRepository;
    private final AgentPassService pass;

    @Value("${agent.pass.enabled:true}")
    private boolean enabled;

    @Value("${agent.pass.local-hour:7}")
    private int localHour;

    private Clock clock = Clock.systemUTC();

    @Scheduled(cron = "0 45 * * * *")
    public void runDuePasses() {
        if (!enabled) {
            return;
        }
        int ran = 0;
        int posted = 0;
        for (AgentProactive state : proactive.findByEnabledTrue()) {
            try {
                User user = userRepository.findById(state.getUserId()).orElse(null);
                if (user == null) {
                    continue;
                }
                ZoneId zone = UserDateResolver.zoneOf(user);
                LocalDate today = ZonedDateTime.now(clock.withZone(zone)).toLocalDate();
                if (ZonedDateTime.now(clock.withZone(zone)).getHour() != localHour
                        || today.equals(state.getLastRunDay())) {
                    continue;
                }
                ran++;
                // No request on this thread, so the user id the log lines carry is set by hand.
                AgentPassService.Outcome outcome =
                        UserContextLogFilter.withUserId(user.getId(), () -> pass.run(user, false));
                posted += outcome == AgentPassService.Outcome.POSTED ? 1 : 0;
            } catch (Exception e) {
                // One account's failure must not end the cycle.
                log.error("The assistant's pass failed for user {}", state.getUserId(), e);
            }
        }
        if (ran > 0) {
            log.info("Assistant pass cycle finished: {} run, {} wrote a note", ran, posted);
        }
    }

    /** Test seams. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void setLocalHour(int localHour) {
        this.localHour = localHour;
    }
}
