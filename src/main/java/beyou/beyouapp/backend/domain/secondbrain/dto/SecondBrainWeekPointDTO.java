package beyou.beyouapp.backend.domain.secondbrain.dto;

import java.time.LocalDate;

/**
 * One closed week of routine on the eight-week line.
 *
 * @param weekStart the Monday
 * @param percent   what was checked over what was asked and not skipped; null for a week with
 *                  nothing asked, which is a gap in the line and not a zero
 */
public record SecondBrainWeekPointDTO(LocalDate weekStart, Integer percent) {}
