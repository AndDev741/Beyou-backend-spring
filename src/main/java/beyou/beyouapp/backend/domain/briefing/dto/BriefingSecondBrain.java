package beyou.beyouapp.backend.domain.briefing.dto;

import java.time.LocalDate;
import java.util.List;

import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;

/**
 * What the morning dialog says about Second Brain, for an account that uses that page.
 *
 * <p>Two things worth a line in the morning, and both are the page's own data read through
 * {@code SecondBrainService.forBriefing}, so the dialog and the page cannot disagree: the drift
 * list is the very list the page heads with.
 *
 * @param reviewWeekStart the Monday of the newest weekly review, when nobody has opened it and
 *                        its week ended at most seven days ago; null otherwise
 * @param drift           what the person is moving away from now; possibly empty
 */
public record BriefingSecondBrain(LocalDate reviewWeekStart, List<SecondBrainDriftItemDTO> drift) {}
