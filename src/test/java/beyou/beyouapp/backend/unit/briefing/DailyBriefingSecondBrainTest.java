package beyou.beyouapp.backend.unit.briefing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.briefing.DailyBriefing;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingNarrator;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingRepository;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingService;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingWrites;
import beyou.beyouapp.backend.domain.briefing.NarrativeStatus;
import beyou.beyouapp.backend.domain.briefing.dto.BriefingSecondBrain;
import beyou.beyouapp.backend.domain.briefing.dto.DailyBriefingResponseDTO;
import beyou.beyouapp.backend.domain.briefing.dto.TodayAhead;
import beyou.beyouapp.backend.domain.briefing.dto.YesterdayRecap;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainDriftKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainService;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;
import beyou.beyouapp.backend.user.User;

/**
 * The Second Brain section of the morning dialog: that it rides along, that it alone is reason
 * enough to show the dialog, and that it is never a reason to pay for prose.
 *
 * <p>What goes into the section is {@code SecondBrainService.forBriefing}, tested with the
 * page. Here that service is a mock, and so is everything else: the subject is the three lines
 * of {@code briefingFor} that decide what to do with what it answers.
 */
class DailyBriefingSecondBrainTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    private static final BriefingSecondBrain SECTION = new BriefingSecondBrain(LocalDate.of(2026, 11, 16),
            List.of(new SecondBrainDriftItemDTO(SecondBrainDriftKind.GONE_QUIET, null, null, null, null, null, null, 4)));

    private DailyBriefingFactsBuilder factsBuilder;
    private DailyBriefingNarrator narrator;
    private DailyBriefingWrites writes;
    private SecondBrainService secondBrain;
    private DailyBriefingService service;
    private User user;

    @BeforeEach
    void setUp() {
        factsBuilder = mock(DailyBriefingFactsBuilder.class);
        narrator = mock(DailyBriefingNarrator.class);
        writes = mock(DailyBriefingWrites.class);
        secondBrain = mock(SecondBrainService.class);
        // Narration ON: the point is that the narrator is left alone by choice, not by a flag.
        service = new DailyBriefingService(factsBuilder, narrator, writes, mock(DailyBriefingRepository.class),
                secondBrain, true);
        user = new User();
        user.setId(UUID.randomUUID());

        // A row whose prose was already given up on today, so the two tests that are not about
        // narration never reach the narrator's pool.
        DailyBriefing row = new DailyBriefing();
        row.setId(UUID.randomUUID());
        row.setNarrativeStatus(NarrativeStatus.UNAVAILABLE);
        when(writes.findOrCreate(any(), any())).thenReturn(row);
    }

    /** A yesterday with no routine and a today with nothing on it: a morning with no dialog. */
    private void anEmptyMorning() {
        when(factsBuilder.build(user, TODAY)).thenReturn(new DailyBriefingFactsBuilder.Facts(
                new YesterdayRecap(TODAY.minusDays(1), false, false, 0, 0, 0d, List.of(), 0, null, 0, 0),
                new TodayAhead(0, false, 0, 0, List.of(), null, List.of(), List.of()),
                null));
    }

    private void aMorningWithARoutine() {
        when(factsBuilder.build(user, TODAY)).thenReturn(new DailyBriefingFactsBuilder.Facts(
                new YesterdayRecap(TODAY.minusDays(1), true, true, 3, 0, 30d, List.of(), 0, null, 0, 0),
                new TodayAhead(3, true, 4, 9, List.of(), null, List.of(), List.of()),
                null));
    }

    @Test
    @DisplayName("on a morning with nothing else, the section alone shows the dialog, and no prose is asked for")
    void theSectionAloneShowsTheDialog() {
        anEmptyMorning();
        when(secondBrain.forBriefing(user, TODAY)).thenReturn(SECTION);
        // The row as findOrCreate makes it: PENDING, which is what would send it to the narrator.
        DailyBriefing fresh = new DailyBriefing();
        fresh.setId(UUID.randomUUID());
        assertThat(fresh.getNarrativeStatus()).isEqualTo(NarrativeStatus.PENDING);
        when(writes.findOrCreate(any(), any())).thenReturn(fresh);

        DailyBriefingResponseDTO briefing = service.briefingFor(user, TODAY);

        assertThat(briefing.secondBrain()).isEqualTo(SECTION);
        assertThat(briefing.worthShowing()).isTrue();
        assertThat(briefing.worthNarrating()).as("the narrator is not given the section").isFalse();
        verify(writes).findOrCreate(user, TODAY);
        assertThat(briefing.narrative().status()).as("no prose and none on its way, so the client does not poll")
                .isEqualTo(NarrativeStatus.UNAVAILABLE);
        verifyNoInteractions(narrator);
        verify(writes, never()).storeNarrative(any(), any(), any());
    }

    @Test
    @DisplayName("with no section and nothing else there is no dialog and no row")
    void nothingAtAllIsNoDialog() {
        anEmptyMorning();
        when(secondBrain.forBriefing(user, TODAY)).thenReturn(null);

        DailyBriefingResponseDTO briefing = service.briefingFor(user, TODAY);

        assertThat(briefing.secondBrain()).isNull();
        assertThat(briefing.worthShowing()).isFalse();
        verifyNoInteractions(writes, narrator);
    }

    @Test
    @DisplayName("on an ordinary morning the section rides along")
    void theSectionRidesAlong() {
        aMorningWithARoutine();
        when(secondBrain.forBriefing(user, TODAY)).thenReturn(SECTION);

        DailyBriefingResponseDTO briefing = service.briefingFor(user, TODAY);

        assertThat(briefing.secondBrain()).isEqualTo(SECTION);
        assertThat(briefing.worthNarrating()).isTrue();
        assertThat(briefing.yesterday().doneCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("a Second Brain read that fails costs the section and nothing else")
    void aFailingReadCostsOnlyTheSection() {
        aMorningWithARoutine();
        when(secondBrain.forBriefing(user, TODAY)).thenThrow(new IllegalStateException("second brain is down"));

        DailyBriefingResponseDTO briefing = service.briefingFor(user, TODAY);

        assertThat(briefing.secondBrain()).isNull();
        assertThat(briefing.worthShowing()).isTrue();
        assertThat(briefing.today().scheduledItemCount()).isEqualTo(3);
    }
}
