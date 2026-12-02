package beyou.beyouapp.backend.domain.secondbrain.dto;

import java.util.UUID;

import beyou.beyouapp.backend.domain.secondbrain.SecondBrainPatternKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainPatternSubjectType;

/**
 * One pattern over the eight closed weeks ending with the last closed one. The clients word it
 * from the kind and the figures; the server sends no sentence. A field a kind does not use is
 * null.
 *
 * @param subjectType what it is about; null for {@code MOOD_LINK}
 * @param subjectId   the live habit, task or category, when the snapshot kept its id and it
 *                    still exists; null otherwise
 * @param name        the item's or the category's name; null for {@code MOOD_LINK}
 * @param weekday     {@code WEEKDAY_MISS}: ISO day of week, 1 Monday to 7 Sunday
 * @param asked       {@code WEEKDAY_MISS}: times it came up on that weekday.
 *                    {@code OFTEN_SKIPPED}: times it came up in the later four weeks
 * @param missed      {@code WEEKDAY_MISS}: of those, times it was not done
 * @param skipped     {@code OFTEN_SKIPPED}: of {@code asked}, times it was skipped
 * @param fromPercent {@code FALLING}, {@code RISING}, {@code AREA_*}: the earlier four weeks.
 *                    {@code MOOD_LINK}: the routine on low-mood days
 * @param toPercent   {@code FALLING}, {@code RISING}, {@code AREA_*}: the later four weeks.
 *                    {@code MOOD_LINK}: the routine on good-mood days
 * @param weeks       {@code LONG_STEADY}: closed weeks in a row, ending with the last closed
 *                    one, with every time done
 */
public record SecondBrainPatternDTO(
    SecondBrainPatternKind kind,
    SecondBrainPatternSubjectType subjectType,
    UUID subjectId,
    String name,
    Integer weekday,
    Integer asked,
    Integer missed,
    Integer skipped,
    Integer fromPercent,
    Integer toPercent,
    Integer weeks
) {}
