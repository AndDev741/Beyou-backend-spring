package beyou.beyouapp.backend.unit.secondbrain;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.secondbrain.SecondBrainCoachScheduler;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainCoachService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainCoachService.Outcome;
import beyou.beyouapp.backend.monitoring.SecondBrainCoachHeartbeat;
import beyou.beyouapp.backend.notification.engagement.NudgeKind;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;

/**
 * When the daily Second Brain pass runs, for whom, and what one failure is allowed to cost.
 * What the pass does for an account is {@code SecondBrainCoachIT}.
 */
class SecondBrainCoachSchedulerUnitTest {

    private static final String UTC = "Etc/UTC";
    /** Three hours behind UTC all year. */
    private static final String SAO_PAULO = "America/Sao_Paulo";

    private UserRepository userRepository;
    private SecondBrainCoachService coach;
    private SecondBrainCoachHeartbeat heartbeat;
    private SecondBrainCoachScheduler scheduler;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        coach = mock(SecondBrainCoachService.class);
        heartbeat = mock(SecondBrainCoachHeartbeat.class);
        scheduler = new SecondBrainCoachScheduler(userRepository, coach, heartbeat);
        when(coach.considerAccount(any())).thenReturn(new Outcome(true, 1, NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW));
    }

    /** Package-private test seams, reached reflectively because the test lives elsewhere. */
    private void configure(boolean enabled, int localHour, int clockHourUtc) throws Exception {
        invoke("setEnabled", boolean.class, enabled);
        invoke("setLocalHour", int.class, localHour);
        invoke("setClock", Clock.class,
                Clock.fixed(Instant.parse(String.format("2026-11-25T%02d:15:00Z", clockHourUtc)), ZoneOffset.UTC));
    }

    private void invoke(String name, Class<?> type, Object value) throws Exception {
        Method method = SecondBrainCoachScheduler.class.getDeclaredMethod(name, type);
        method.setAccessible(true);
        method.invoke(scheduler, value);
    }

    private User accountIn(String timezone) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setTimezone(timezone);
        return user;
    }

    @Test
    @DisplayName("the kill switch stops the whole pass, heartbeat included")
    void doesNothingWhileDisabled() throws Exception {
        configure(false, 8, 8);

        scheduler.runDuePasses();

        verifyNoInteractions(userRepository, coach, heartbeat);
    }

    @Test
    @DisplayName("each timezone gets its pass at eight in the morning there, and at no other hour")
    void runsAtTheLocalHour() throws Exception {
        // 11:15 UTC is 08:15 in São Paulo.
        configure(true, 8, 11);
        User inSaoPaulo = accountIn(SAO_PAULO);
        when(userRepository.findDistinctTimezones()).thenReturn(List.of(UTC, SAO_PAULO));
        when(userRepository.findAllByTimezone(SAO_PAULO)).thenReturn(List.of(inSaoPaulo));

        scheduler.runDuePasses();

        verify(coach).considerAccount(inSaoPaulo);
        verify(userRepository, never()).findAllByTimezone(UTC);
        verify(heartbeat).signalCycleCompleted();
    }

    @Test
    @DisplayName("an hour with no timezone due still reports the job alive")
    void aQuietHourStillSignals() throws Exception {
        configure(true, 8, 3);
        when(userRepository.findDistinctTimezones()).thenReturn(List.of(UTC));

        scheduler.runDuePasses();

        verify(coach, never()).considerAccount(any());
        verify(heartbeat).signalCycleCompleted();
    }

    @Test
    @DisplayName("one failing account does not stop the others")
    void survivesOneFailingAccount() throws Exception {
        configure(true, 8, 8);
        User exploding = accountIn(UTC);
        User fine = accountIn(UTC);
        when(userRepository.findDistinctTimezones()).thenReturn(List.of(UTC));
        when(userRepository.findAllByTimezone(UTC)).thenReturn(List.of(exploding, fine));
        when(coach.considerAccount(exploding)).thenThrow(new IllegalStateException("boom"));

        scheduler.runDuePasses();

        verify(coach).considerAccount(fine);
        verify(heartbeat).signalCycleCompleted();
    }

    @Test
    @DisplayName("an unusable timezone does not end the cycle")
    void survivesAnUnparseableTimezone() throws Exception {
        configure(true, 8, 8);
        User fine = accountIn(UTC);
        when(userRepository.findDistinctTimezones()).thenReturn(List.of("Not/AZone", UTC));
        when(userRepository.findAllByTimezone(UTC)).thenReturn(List.of(fine));

        scheduler.runDuePasses();

        verify(coach).considerAccount(fine);
        verify(heartbeat).signalCycleCompleted();
    }
}
