package beyou.beyouapp.backend.domain.secondbrain.dto;

import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeeklyReview;
import jakarta.validation.constraints.Size;

/**
 * What the person wants from the week ahead, set on the newest review.
 *
 * @param text at most {@link SecondBrainWeeklyReview#INTENTION_MAX} characters. Blank or
 *             missing clears the intention, so there is no {@code @NotBlank}
 */
public record SecondBrainIntentionRequestDTO(@Size(max = SecondBrainWeeklyReview.INTENTION_MAX) String text) {}
