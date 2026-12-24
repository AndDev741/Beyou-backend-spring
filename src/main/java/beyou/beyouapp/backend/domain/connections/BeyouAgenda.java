package beyou.beyouapp.backend.domain.connections;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.calendar.CalendarService;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarTaskResponseDTO;
import beyou.beyouapp.backend.domain.routine.schedule.WeekDay;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.DiaryRoutineService;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.DiaryRoutineResponseDTO;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.DiaryRoutineResponseDTO.RoutineSectionResponseDTO;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;

/**
 * The Beyou side of a day, in the shape that sits next to a Google calendar: which routine
 * blocks run and when, and which calendar tasks are on it.
 *
 * <p>This is the point of connecting Google at all. An event at 18:00 means little alone; next
 * to "Gym, 18:00 to 19:00" it is a clash the assistant can name.
 */
@Component
@RequiredArgsConstructor
public class BeyouAgenda {

    private final DiaryRoutineService diaryRoutineService;
    private final CalendarService calendarService;

    /** One timed block of a routine. {@code start} and {@code end} are HH:mm, or null when the section has no window. */
    public record RoutineBlock(String routine, String section, String start, String end) {}

    /**
     * The routine blocks of each day in the range, by the weekdays each routine is scheduled
     * on. Days with none are left out.
     */
    public Map<LocalDate, List<RoutineBlock>> routineBlocks(UUID userId, LocalDate from, LocalDate to) {
        List<DiaryRoutineResponseDTO> routines = diaryRoutineService.getAllDiaryRoutines(userId);
        Map<LocalDate, List<RoutineBlock>> byDay = new LinkedHashMap<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            WeekDay weekDay = WeekDay.valueOf(day.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH));
            List<RoutineBlock> blocks = new ArrayList<>();
            for (DiaryRoutineResponseDTO routine : routines) {
                if (routine.schedule() == null || routine.schedule().days() == null
                        || !routine.schedule().days().contains(weekDay)) {
                    continue;
                }
                for (RoutineSectionResponseDTO section : routine.routineSections()) {
                    blocks.add(new RoutineBlock(routine.name(), section.name(),
                            blankToNull(section.startTime()), blankToNull(section.endTime())));
                }
            }
            if (!blocks.isEmpty()) {
                byDay.put(day, blocks);
            }
        }
        return byDay;
    }

    /** Beyou's own calendar tasks in the range, done or not. */
    public List<CalendarTaskResponseDTO> tasks(User user, LocalDate from, LocalDate to) {
        return calendarService.tasksBetween(user, from, to);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
