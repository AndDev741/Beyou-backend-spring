package beyou.beyouapp.backend.domain.notebook.cycle.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A cycle's study, day by day, for at most 31 days.
 *
 * @param topics the cycle's subjects, for the legend
 */
public record StudyHistoryDTO(UUID cycleId, LocalDate from, LocalDate to, List<SubjectRefDTO> topics, List<Day> days) {

    /**
     * @param plannedMinutes the week's minutes for that weekday, as the week is configured now
     * @param minutes        pomodoros plus logged sessions that day
     * @param entries        in time order
     */
    // Named for the spec: two other DTOs have a Day of their own, and the generator keeps one per name
    @Schema(name = "StudyHistoryDay")
    public record Day(LocalDate date, int plannedMinutes, int minutes, List<TopicMinutes> byTopic,
            List<HistoryEntryDTO> entries) {
    }

    public record TopicMinutes(UUID topicId, int minutes) {
    }
}
