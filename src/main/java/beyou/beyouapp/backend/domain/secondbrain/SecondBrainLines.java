package beyou.beyouapp.backend.domain.secondbrain;

import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainPatternDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Area;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Day;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalBehind;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalDone;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.GoalMoved;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Goals;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Item;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Mood;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO.Routine;

/**
 * A closed week, the patterns and the drift list as plain English sentences, one fact each.
 *
 * <p>This is what a model reads, never what a person reads: the clients word the same facts
 * themselves, in the person's language, from the DTOs. Two readers use these lines, the Second
 * Brain prompts and the assistant's {@code readSecondBrainWeek} tool, and they share them so the
 * overview and a chat cannot be told two versions of the same week.
 *
 * <p>Every number is written finished, for the reason {@code DailyBriefingFactsBuilder} gives:
 * a model asked to subtract the skips gets it wrong. No line carries an ISO date, so a prompt
 * built from them has none to copy. Every name goes through {@link SecondBrainData#inline}: it
 * is something the person typed, and it must stay one line of a list that cannot close the
 * data block.
 */
final class SecondBrainLines {

    private SecondBrainLines() {}

    // ---- the week ----

    /** The week's facts, one line each. Empty when the week has none. */
    static List<String> week(SecondBrainReviewFacts facts) {
        List<String> lines = new ArrayList<>();
        Routine routine = facts.routine();
        if (routine != null) {
            lines.add(routine(routine));
            lines.add(days(routine.days()));
            for (Item item : routine.slipping()) {
                lines.add("Slipping: " + quote(item.name()) + " was done " + item.checked() + " of the "
                        + item.asked() + " times it came up" + skippedAndOpen(item) + ".");
            }
            for (Item item : routine.steady()) {
                lines.add("Steady: " + quote(item.name()) + " was done all " + item.asked() + " times it came up.");
            }
            for (String name : routine.recovered()) {
                lines.add("Back on track: " + quote(name) + " was slipping the week before and was kept in this one.");
            }
            for (String name : routine.newlySlipping()) {
                lines.add("Newly slipping: " + quote(name) + " was not slipping the week before.");
            }
        }
        Goals goals = facts.goals();
        if (goals != null) {
            for (GoalDone goal : goals.completed()) {
                lines.add("Goal completed in the week: " + quote(goal.name()) + ".");
            }
            for (GoalMoved goal : goals.moved()) {
                String unit = SecondBrainData.inline(goal.unit());
                lines.add("Goal " + quote(goal.name()) + " moved from " + number(goal.from()) + " to "
                        + number(goal.to()) + (unit.isEmpty() ? "" : " " + unit) + ", of a target of "
                        + number(goal.target()) + ".");
            }
            for (GoalBehind goal : goals.behind()) {
                lines.add("Goal " + quote(goal.name()) + " " + behind(goal.daysRemaining()));
            }
        }
        for (Area area : facts.areas() == null ? List.<Area>of() : facts.areas()) {
            lines.add("Life area " + quote(area.name()) + ": " + area.percent() + "% of its routine items checked"
                    + (area.previousPercent() == null ? "" : " (the week before: " + area.previousPercent() + "%)")
                    + ".");
        }
        Mood mood = facts.mood();
        if (mood != null) {
            lines.add("Mood, levels only (1 awful to 5 great): averaged " + number(mood.average()) + " over "
                    + mood.daysLogged() + (mood.daysLogged() == 1 ? " day" : " days") + " logged"
                    + (mood.previousAverage() == null ? ""
                            : " (the week before: " + number(mood.previousAverage()) + ")")
                    + ".");
        }
        return lines;
    }

    private static String routine(Routine routine) {
        int answered = routine.asked() - routine.skipped();
        StringBuilder sb = new StringBuilder("Routine: ");
        if (routine.percent() == null) {
            return sb.append("all ").append(routine.asked())
                    .append(" routine items that came up were skipped, so the week has no percentage.").toString();
        }
        sb.append(routine.checked()).append(" of the ").append(answered)
          .append(" routine items asked were checked, ").append(routine.percent()).append('%');
        sb.append(routine.previousPercent() == null
                ? " (nothing was asked the week before)"
                : " (the week before: " + routine.previousPercent() + "%)");
        sb.append('.');
        if (routine.skipped() > 0) {
            sb.append(' ').append(routine.skipped()).append(routine.skipped() == 1 ? " more was" : " more were")
              .append(" skipped. A skip is a choice the person made and is left out of the percentages.");
        }
        return sb.toString();
    }

    private static String days(List<Day> days) {
        List<String> parts = new ArrayList<>();
        for (Day day : days) {
            int answered = day.asked() - day.skipped();
            parts.add(weekday(day.date().getDayOfWeek().getValue()) + " "
                    + (answered == 0 ? "nothing asked" : day.checked() + " of " + answered));
        }
        return "Checked by day: " + String.join(", ", parts) + ".";
    }

    private static String skippedAndOpen(Item item) {
        List<String> parts = new ArrayList<>();
        if (item.skipped() > 0) {
            parts.add(item.skipped() + " skipped");
        }
        int leftOpen = item.asked() - item.checked() - item.skipped();
        if (leftOpen > 0) {
            parts.add(leftOpen + " left open");
        }
        return parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")";
    }

    // ---- patterns ----

    static List<String> patterns(List<SecondBrainPatternDTO> patterns) {
        return patterns.stream().map(SecondBrainLines::pattern).toList();
    }

    private static String pattern(SecondBrainPatternDTO pattern) {
        return switch (pattern.kind()) {
            case WEEKDAY_MISS -> subject(pattern) + " is missed on " + weekday(pattern.weekday())
                    + "s: not done " + pattern.missed() + " of the " + pattern.asked()
                    + " times it came up on that day.";
            case FALLING -> subject(pattern) + " is falling: done " + pattern.fromPercent()
                    + "% of the time in the first four weeks and " + pattern.toPercent() + "% in the last four.";
            case RISING -> subject(pattern) + " is rising: done " + pattern.fromPercent()
                    + "% of the time in the first four weeks and " + pattern.toPercent() + "% in the last four.";
            case OFTEN_SKIPPED -> subject(pattern) + " is skipped a lot: skipped " + pattern.skipped()
                    + " of the " + pattern.asked() + " times it came up in the last four weeks.";
            case LONG_STEADY -> subject(pattern) + " was done every time it came up for " + pattern.weeks()
                    + " weeks in a row.";
            case AREA_FALLING -> subject(pattern) + " is falling: " + pattern.fromPercent()
                    + "% of its routine items checked in the first four weeks and " + pattern.toPercent()
                    + "% in the last four.";
            case AREA_RISING -> subject(pattern) + " is rising: " + pattern.fromPercent()
                    + "% of its routine items checked in the first four weeks and " + pattern.toPercent()
                    + "% in the last four.";
            case MOOD_LINK -> "Mood and routine move together: " + pattern.fromPercent()
                    + "% of the routine was checked on low-mood days (level " + SecondBrainPatterns.MOOD_LOW_MAX
                    + " or lower) and " + pattern.toPercent() + "% on good days (level "
                    + SecondBrainPatterns.MOOD_GOOD_MIN + " or higher). This says they move together, not that"
                    + " one causes the other.";
        };
    }

    private static String subject(SecondBrainPatternDTO pattern) {
        if (pattern.subjectType() == null) {
            return quote(pattern.name());
        }
        return switch (pattern.subjectType()) {
            case HABIT -> "The habit " + quote(pattern.name());
            case TASK -> "The task " + quote(pattern.name());
            case CATEGORY -> "Life area " + quote(pattern.name());
        };
    }

    // ---- drift ----

    static List<String> drift(List<SecondBrainDriftItemDTO> drift) {
        return drift.stream().map(SecondBrainLines::drift).toList();
    }

    private static String drift(SecondBrainDriftItemDTO item) {
        return switch (item.kind()) {
            case GONE_QUIET -> "Nothing on the routine was checked for " + item.days()
                    + " days in a row, ending yesterday.";
            case HABIT_SLIPPING -> "The habit " + quote(item.name()) + " was done " + item.checked()
                    + " of the last " + item.asked() + " times it came up, and it was being kept in the three"
                    + " weeks before that.";
            case GOAL_BEHIND -> "The goal " + quote(item.name()) + " " + behind(item.daysRemaining());
        };
    }

    // ---- the sections a prompt carries ----

    /** The PATTERNS section. Says so when there is none, which keeps the model from inventing one. */
    static void appendPatterns(StringBuilder sb, List<SecondBrainPatternDTO> patterns) {
        sb.append("PATTERNS (last eight weeks)\n");
        if (patterns.isEmpty()) {
            sb.append("- No pattern stands out. One takes a few weeks of routine history to show.\n");
        }
        patterns(patterns).forEach(line -> sb.append("- ").append(line).append('\n'));
    }

    static void appendDrift(StringBuilder sb, List<SecondBrainDriftItemDTO> drift) {
        sb.append("DRIFT (what the person is moving away from right now)\n");
        if (drift.isEmpty()) {
            sb.append("- Nothing is drifting.\n");
        }
        drift(drift).forEach(line -> sb.append("- ").append(line).append('\n'));
    }

    // ---- shared ----

    private static String behind(long daysRemaining) {
        if (daysRemaining < 0) {
            return "ended " + (-daysRemaining) + (daysRemaining == -1 ? " day" : " days")
                    + " ago without reaching its target.";
        }
        if (daysRemaining == 0) {
            return "is behind its pace and ends today.";
        }
        return "is behind its pace with " + daysRemaining + (daysRemaining == 1 ? " day" : " days") + " left.";
    }

    private static String quote(String name) {
        return "\"" + SecondBrainData.inline(name) + "\"";
    }

    private static String weekday(int isoDay) {
        return DayOfWeek.of(isoDay).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    /** Whole numbers without a trailing .0, which is how a person writes a count. */
    static String number(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }
}
