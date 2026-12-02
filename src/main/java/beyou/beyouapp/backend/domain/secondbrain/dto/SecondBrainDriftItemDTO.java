package beyou.beyouapp.backend.domain.secondbrain.dto;

import java.util.UUID;

import beyou.beyouapp.backend.domain.secondbrain.SecondBrainDriftKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSubjectType;

/**
 * One thing the person is moving away from. The page, the morning dialog and the assistant are
 * given the same list. A field a kind does not use is null.
 *
 * @param subjectType   HABIT or GOAL; null for {@code GONE_QUIET}
 * @param subjectId     the habit or the goal, never null for the two kinds that have one
 * @param name          its name; null for {@code GONE_QUIET}
 * @param asked         {@code HABIT_SLIPPING}: times it came up over the seven days ending
 *                      yesterday, skips included
 * @param checked       {@code HABIT_SLIPPING}: of those, times it was done
 * @param daysRemaining {@code GOAL_BEHIND}: days to the end date, negative once it passed
 * @param days          {@code GONE_QUIET}: days in a row ending yesterday with routine items
 *                      asked and none checked
 */
public record SecondBrainDriftItemDTO(
    SecondBrainDriftKind kind,
    SecondBrainSubjectType subjectType,
    UUID subjectId,
    String name,
    Integer asked,
    Integer checked,
    Long daysRemaining,
    Integer days
) {}
