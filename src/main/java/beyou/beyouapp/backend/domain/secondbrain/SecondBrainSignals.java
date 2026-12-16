package beyou.beyouapp.backend.domain.secondbrain;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder;
import beyou.beyouapp.backend.domain.briefing.DailyBriefingNarrator;
import beyou.beyouapp.backend.domain.briefing.WeekSignals;
import beyou.beyouapp.backend.domain.briefing.dto.GoalAhead;
import beyou.beyouapp.backend.domain.briefing.dto.GoalPace;
import beyou.beyouapp.backend.domain.calendar.CalendarTask;
import beyou.beyouapp.backend.domain.calendar.CalendarTaskRepository;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.goal.GoalRepository;
import beyou.beyouapp.backend.domain.habit.HabitRepository;
import beyou.beyouapp.backend.domain.mood.MoodEntryRepository;
import beyou.beyouapp.backend.domain.notebook.NotebookPage;
import beyou.beyouapp.backend.domain.notebook.NotebookProgressService;
import beyou.beyouapp.backend.domain.notebook.ProgressGraph;
import beyou.beyouapp.backend.domain.notebook.dto.ProgressDTO;
import beyou.beyouapp.backend.domain.quicknote.QuickNote;
import beyou.beyouapp.backend.domain.quicknote.QuickNoteRepository;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshotRepository;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotCheck;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Live;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.LiveItem;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAreaDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainDriftItemDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainPatternDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainQuestionDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainRoutineDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainRoutineItemDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeekPointDTO;
import beyou.beyouapp.backend.domain.task.TaskRepository;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;

/**
 * What Second Brain reads from the rest of Beyou, and the only place it reads it.
 *
 * <p>Two outputs from the same reads: the blocks the page draws ({@link #blocks}) and the text
 * the model is given ({@link #promptData}). Both take the set of enabled sources, and <b>a
 * source that is off is not queried at all</b>, so it cannot reach the page or a prompt by any
 * path through here.
 *
 * <p><b>The snapshots are read once per call</b>, for the whole window a call needs
 * ({@link #read}), and every block is a slice of that list in memory: the fortnight of the
 * routine and areas blocks, the eight closed weeks of the patterns, the four weeks of drift,
 * the closed week of the review. A block that queried its own days would put the page back at
 * one snapshot query per block.
 *
 * <p>Like the briefing's facts, every number is computed here and handed to the model finished.
 * The week's patterns and the goals come from {@link DailyBriefingFactsBuilder}, so this page
 * and the morning dialog cannot disagree about the same week.
 *
 * <p><b>The mood journal is never read.</b> Mood comes through
 * {@link MoodEntryRepository#findLevels}, which does not select the note. The notebook
 * contributes topic titles and progress, never what a page says.
 */
@Component
@RequiredArgsConstructor
public class SecondBrainSignals {

    /** The areas block looks at the same two weeks the routine block does. */
    static final int AREA_DAYS = DailyBriefingFactsBuilder.SIGNAL_DAYS;
    /** How far ahead an open calendar task is worth telling the model about. */
    static final int CALENDAR_AHEAD_DAYS = 21;
    /** Caps on what one prompt carries from each list source. */
    static final int MAX_CALENDAR_TASKS = 30;
    static final int MAX_TOPICS = 20;
    static final int MAX_IDEAS = 15;

    private final DailyBriefingFactsBuilder briefingFacts;
    private final RoutineSnapshotRepository snapshotRepository;
    private final HabitRepository habitRepository;
    private final TaskRepository taskRepository;
    private final GoalRepository goalRepository;
    private final MoodEntryRepository moodEntryRepository;
    private final CalendarTaskRepository calendarTaskRepository;
    private final NotebookProgressService notebookProgressService;
    private final QuickNoteRepository quickNoteRepository;
    private final SecondBrainNotes notes;

    /**
     * What the page draws from the person's data.
     *
     * @param goalsAhead empty when GOALS is off
     * @param routine    null when ROUTINES is off
     * @param areas      empty when ROUTINES is off
     * @param weeks      the eight closed weeks, oldest first. Empty when ROUTINES is off
     * @param patterns   what those weeks show. Empty when ROUTINES is off
     * @param drift      what the person is moving away from now
     * @param closedWeek the last closed week as it stands now. Not on the wire: the service
     *                   stores it when a review is written, and asks it whether one is due
     */
    public record Blocks(List<GoalAhead> goalsAhead, SecondBrainRoutineDTO routine, List<SecondBrainAreaDTO> areas,
                         List<SecondBrainWeekPointDTO> weeks, List<SecondBrainPatternDTO> patterns,
                         List<SecondBrainDriftItemDTO> drift, SecondBrainReviewFacts closedWeek) {}

    /**
     * The page's blocks, from one snapshot read.
     *
     * <p>Mood levels are read when MOOD is on: the mood pattern and the closed week's average
     * need them. They show as two numbers and never as text.
     *
     * @param keptGoalValues what the previous stored review kept for each open goal, or null
     *                       with none. Second Brain's own data, so the caller reads it and
     *                       hands it in
     */
    @Transactional(readOnly = true)
    public Blocks blocks(User user, LocalDate today, Set<SecondBrainSource> enabled,
                         Map<UUID, Double> keptGoalValues) {
        Read read = read(user, today, enabled, SecondBrainWeek.windowStart(today), true);
        return new Blocks(
                read.goalsAhead(),
                read.on(SecondBrainSource.ROUTINES) ? toRoutine(read.week()) : null,
                read.areas(),
                read.weeks(),
                read.patterns(),
                read.drift(),
                read.closedWeek(keptGoalValues));
    }

    /**
     * The drift list alone, for the morning dialog, the refill and the coach pass, which need
     * nothing else of the page. Reads only the days drift looks at, and no mood. The same list
     * {@link #blocks} answers, because both cut it from the same days by the same rules.
     */
    @Transactional(readOnly = true)
    public List<SecondBrainDriftItemDTO> drift(User user, LocalDate today, Set<SecondBrainSource> enabled) {
        if (!enabled.contains(SecondBrainSource.ROUTINES) && !enabled.contains(SecondBrainSource.GOALS)) {
            return List.of();
        }
        return read(user, today, enabled, SecondBrainDrift.windowStart(today), false).drift();
    }

    /**
     * Everything the model may know about the person, as plain labelled lines: one section per
     * enabled source, the patterns and the drift those sources show, then the profile, this
     * week's intention and the notes on their things. An enabled source with nothing in it says
     * so, which keeps the model from inventing what it was not given. A disabled one is absent.
     * The profile, the intention and the notes are always there: they are what the person told
     * Beyou, not data Beyou reads from elsewhere, and no switch governs them.
     *
     * <p>No date is written in ISO form. Days are given as distances from today, so the model
     * has nothing to copy a date from.
     *
     * @param intention what the person said they want from the current week, or null with none.
     *                  Second Brain's own data, handed in like {@code facts}
     */
    @Transactional(readOnly = true)
    public String promptData(User user, LocalDate today, Set<SecondBrainSource> enabled,
                             List<SecondBrainFactDTO> facts, String intention) {
        Read read = read(user, today, enabled, SecondBrainWeek.windowStart(today), true);
        List<SecondBrainPatternDTO> patterns = read.patterns();
        List<SecondBrainDriftItemDTO> drift = read.drift();
        StringBuilder sb = new StringBuilder();
        if (enabled.contains(SecondBrainSource.ROUTINES)) {
            appendRoutines(sb, read.week(), read.areas());
        }
        if (enabled.contains(SecondBrainSource.GOALS)) {
            appendGoals(sb, read.goalsAhead());
        }
        if (enabled.contains(SecondBrainSource.MOOD)) {
            appendMood(sb, read.week());
        }
        if (enabled.contains(SecondBrainSource.CALENDAR)) {
            appendCalendar(sb, user.getId(), today);
        }
        if (enabled.contains(SecondBrainSource.NOTEBOOK)) {
            appendNotebook(sb, user.getId());
        }
        if (enabled.contains(SecondBrainSource.IDEAS)) {
            appendIdeas(sb, user.getId());
        }
        // Patterns are routine history; drift is routine history and goals. Each section is
        // there while a source behind it is on.
        if (enabled.contains(SecondBrainSource.ROUTINES)) {
            SecondBrainLines.appendPatterns(sb, patterns);
        }
        if (enabled.contains(SecondBrainSource.ROUTINES) || enabled.contains(SecondBrainSource.GOALS)) {
            SecondBrainLines.appendDrift(sb, drift);
        }
        appendFacts(sb, facts);
        appendIntention(sb, "THIS WEEK'S INTENTION (what the person said they want from this week)", intention);

        List<String> named = new ArrayList<>();
        read.week().slipping().forEach(item -> named.add(item.name()));
        read.week().steady().forEach(item -> named.add(item.name()));
        read.goalsAhead().forEach(goal -> named.add(goal.name()));
        named.addAll(namedIn(patterns, drift));
        appendNotes(sb, notes.forPrompt(user.getId(), named), today, UserDateResolver.zoneOf(user));
        return sb.toString();
    }

    /**
     * What the weekly review's paragraph is written from: the closed week's facts as they were
     * stored, the patterns and the drift as they stand now, the profile, the intention the
     * person set for that week, and the notes on the things those name. The caller appends the
     * recent answers, as it does for the overview.
     *
     * <p>The week's numbers come from the stored review and not from a fresh read, so the
     * paragraph describes the same week the page shows under it.
     *
     * @param weekEnd           the Sunday the week closed on
     * @param previousIntention what the person said they wanted from the week under review
     */
    @Transactional(readOnly = true)
    public String reviewData(User user, LocalDate today, LocalDate weekEnd, SecondBrainReviewFacts week,
                             Blocks blocks, List<SecondBrainFactDTO> facts, String previousIntention) {
        StringBuilder sb = new StringBuilder();
        sb.append("THE WEEK (Monday to Sunday, it ended ").append(daysAgo(weekEnd, today)).append(")\n");
        List<String> lines = SecondBrainLines.week(week);
        if (lines.isEmpty()) {
            sb.append("- Nothing was recorded.\n");
        }
        lines.forEach(line -> sb.append("- ").append(line).append('\n'));
        SecondBrainLines.appendPatterns(sb, blocks.patterns());
        SecondBrainLines.appendDrift(sb, blocks.drift());
        appendFacts(sb, facts);
        appendIntention(sb, "INTENTION FOR THIS WEEK (what the person said, before it began, that they wanted from it)",
                previousIntention);

        List<String> named = new ArrayList<>();
        if (week.routine() != null) {
            week.routine().slipping().forEach(item -> named.add(item.name()));
            named.addAll(week.routine().recovered());
            week.routine().steady().forEach(item -> named.add(item.name()));
        }
        if (week.goals() != null) {
            week.goals().completed().forEach(goal -> named.add(goal.name()));
            week.goals().moved().forEach(goal -> named.add(goal.name()));
            week.goals().behind().forEach(goal -> named.add(goal.name()));
        }
        named.addAll(namedIn(blocks.patterns(), blocks.drift()));
        appendNotes(sb, notes.forPrompt(user.getId(), named), today, UserDateResolver.zoneOf(user));
        return sb.toString();
    }

    /**
     * The names the patterns and the drift list mention. Their notes go first, so when a habit
     * slips the model has the reason the person gave for it on the same page.
     */
    private static List<String> namedIn(List<SecondBrainPatternDTO> patterns, List<SecondBrainDriftItemDTO> drift) {
        List<String> named = new ArrayList<>();
        drift.forEach(item -> {
            if (item.name() != null) {
                named.add(item.name());
            }
        });
        patterns.forEach(pattern -> {
            if (pattern.name() != null) {
                named.add(pattern.name());
            }
        });
        return named;
    }

    // ---- the shared reads ----

    /**
     * What one call read, and the blocks cut from it.
     *
     * @param snapshots from the call's first day to yesterday, oldest first. Empty with ROUTINES off
     * @param moods     levels by day over the same days. Empty with MOOD off or not asked for
     * @param live      the habits and tasks that exist now. Empty when there are no snapshots
     * @param goals     every goal. Empty with GOALS off
     * @param ranked    the open ones with their pace, nearest end first
     */
    private record Read(LocalDate today, Set<SecondBrainSource> enabled, List<RoutineSnapshot> snapshots,
                        Map<LocalDate, Integer> moods, Live live, List<Goal> goals, List<GoalAhead> ranked) {

        boolean on(SecondBrainSource source) {
            return enabled.contains(source);
        }

        LocalDate yesterday() {
            return today.minusDays(1);
        }

        /** The fourteen days ending yesterday, which the routine and areas blocks read. */
        List<RoutineSnapshot> fortnight() {
            return SecondBrainWeek.between(snapshots, yesterday().minusDays(AREA_DAYS - 1L), yesterday());
        }

        /** Exactly the fortnight: {@code buildSignals} takes everything before its week as "last week". */
        WeekSignals week() {
            return DailyBriefingFactsBuilder.buildSignals(fortnight(), moods, yesterday());
        }

        /** The goals the page shows, which are the briefing's. */
        List<GoalAhead> goalsAhead() {
            return ranked.stream().limit(DailyBriefingFactsBuilder.MAX_GOALS_AHEAD).toList();
        }

        /**
         * The two weeks by category: which life areas the person keeps up and which they let
         * go. Only categories with something asked appear, best percentage first.
         */
        List<SecondBrainAreaDTO> areas() {
            List<SecondBrainAreaDTO> areas = new ArrayList<>();
            SecondBrainWeek.areaCounts(fortnight(), live).values().forEach(count -> areas.add(
                    new SecondBrainAreaDTO(count.category().getId(), count.category().getName(),
                            count.category().getIconId(), count.asked(), count.checked(), count.percent())));
            areas.sort(Comparator.comparing(SecondBrainAreaDTO::percent).reversed()
                    .thenComparing(Comparator.comparingInt(SecondBrainAreaDTO::asked).reversed())
                    .thenComparing(SecondBrainAreaDTO::name));
            return List.copyOf(areas);
        }

        List<SecondBrainWeekPointDTO> weeks() {
            if (!on(SecondBrainSource.ROUTINES)) {
                return List.of();
            }
            List<SecondBrainWeekPointDTO> weeks = new ArrayList<>();
            LocalDate first = SecondBrainWeek.windowStart(today);
            for (int week = 0; week < SecondBrainWeek.CLOSED_WEEKS; week++) {
                LocalDate start = first.plusWeeks(week);
                weeks.add(new SecondBrainWeekPointDTO(start, SecondBrainWeek.tally(
                        SecondBrainWeek.between(snapshots, start, SecondBrainWeek.endOf(start))).percent()));
            }
            return weeks;
        }

        List<SecondBrainPatternDTO> patterns() {
            LocalDate first = SecondBrainWeek.windowStart(today);
            LocalDate last = SecondBrainWeek.endOf(SecondBrainWeek.lastClosedStart(today));
            return SecondBrainPatterns.find(SecondBrainWeek.between(snapshots, first, last), first, moods, live);
        }

        List<SecondBrainDriftItemDTO> drift() {
            return SecondBrainDrift.find(
                    SecondBrainWeek.between(snapshots, SecondBrainDrift.windowStart(today), yesterday()),
                    today, live, goalsAhead());
        }

        SecondBrainReviewFacts closedWeek(Map<UUID, Double> keptGoalValues) {
            LocalDate start = SecondBrainWeek.lastClosedStart(today);
            return SecondBrainReviewFacts.of(start,
                    on(SecondBrainSource.ROUTINES),
                    SecondBrainWeek.between(snapshots, start, SecondBrainWeek.endOf(start)),
                    SecondBrainWeek.between(snapshots, start.minusDays(7), start.minusDays(1)),
                    live,
                    on(SecondBrainSource.GOALS), goals, ranked, keptGoalValues,
                    on(SecondBrainSource.MOOD), moods);
        }
    }

    /**
     * The one read behind every block of a call.
     *
     * @param from     the first day the call needs. The snapshots and the mood levels are read
     *                 from there to yesterday, each in one query
     * @param withMood false for a caller that shows no mood figure, and then MOOD is not queried
     */
    private Read read(User user, LocalDate today, Set<SecondBrainSource> enabled, LocalDate from, boolean withMood) {
        UUID userId = user.getId();
        LocalDate yesterday = today.minusDays(1);

        List<RoutineSnapshot> snapshots = enabled.contains(SecondBrainSource.ROUTINES)
                ? snapshots(userId, from, yesterday)
                : List.of();

        Map<LocalDate, Integer> moods = new HashMap<>();
        if (withMood && enabled.contains(SecondBrainSource.MOOD)) {
            for (Object[] row : moodEntryRepository.findLevels(userId, from, yesterday)) {
                moods.put((LocalDate) row[0], (Integer) row[1]);
            }
        }

        List<Goal> goals = enabled.contains(SecondBrainSource.GOALS)
                ? goalRepository.findAllByUserId(userId).orElseGet(List::of)
                : List.of();

        return new Read(today, enabled, snapshots, moods,
                snapshots.isEmpty() ? Live.NONE : live(userId),
                goals, briefingFacts.openGoalsRanked(goals, today));
    }

    /**
     * The snapshots of a range as the blocks read them: the day and the checks, nothing else.
     *
     * <p>Two narrow queries in place of the repository's entity read. That read joins the
     * checks to their snapshot, so every check row brings its snapshot's structure along, and
     * the page reads nine weeks on every visit (see
     * {@link RoutineSnapshotRepository#findDaysByUserIdAndSnapshotDateBetween}). Nothing in
     * Second Brain reads the structure.
     *
     * <p>What comes back are holders and not managed entities: they carry an id, a day and
     * their checks, and every other field is empty. They are for reading and must never be
     * saved. A snapshot without checks is kept, so a day the routine ran still counts as one.
     */
    private List<RoutineSnapshot> snapshots(UUID userId, LocalDate from, LocalDate to) {
        Map<UUID, RoutineSnapshot> byId = new LinkedHashMap<>();
        for (Object[] row : snapshotRepository.findDaysByUserIdAndSnapshotDateBetween(userId, from, to)) {
            RoutineSnapshot holder = new RoutineSnapshot();
            holder.setId((UUID) row[0]);
            holder.setSnapshotDate((LocalDate) row[1]);
            byId.put(holder.getId(), holder);
        }
        if (byId.isEmpty()) {
            return List.of();
        }
        for (Object[] row : snapshotRepository.findChecksByUserIdAndSnapshotDateBetween(userId, from, to)) {
            RoutineSnapshot holder = byId.get((UUID) row[1]);
            if (holder != null) {
                holder.getChecks().add((SnapshotCheck) row[0]);
            }
        }
        return List.copyOf(byId.values());
    }

    /**
     * The habits and tasks the account has now, with their categories. A snapshot check
     * remembers the habit or task it was made from ({@code originalItemId}), and that item
     * carries its name and its categories. Both reads fetch the categories in the same query
     * (see the repositories).
     */
    private Live live(UUID userId) {
        Map<UUID, LiveItem> habits = new HashMap<>();
        habitRepository.findAllByUserId(userId)
                .forEach(habit -> habits.put(habit.getId(), new LiveItem(habit.getName(), habit.getCategories())));
        Map<UUID, LiveItem> tasks = new HashMap<>();
        taskRepository.findAllByUserId(userId).orElseGet(List::of)
                .forEach(task -> tasks.put(task.getId(), new LiveItem(task.getName(), task.getCategories())));
        return new Live(habits, tasks);
    }

    private static SecondBrainRoutineDTO toRoutine(WeekSignals week) {
        return new SecondBrainRoutineDTO(
                week.thisWeekPercent(),
                week.previousWeekPercent(),
                week.slipping().stream().map(SecondBrainSignals::toItem).toList(),
                week.steady().stream().map(SecondBrainSignals::toItem).toList());
    }

    private static SecondBrainRoutineItemDTO toItem(WeekSignals.ItemPattern pattern) {
        return new SecondBrainRoutineItemDTO(pattern.name(), pattern.asked(), pattern.checked(), pattern.skipped());
    }

    // ---- the prompt's sections ----

    private static void appendRoutines(StringBuilder sb, WeekSignals week, List<SecondBrainAreaDTO> areas) {
        sb.append("ROUTINES\n");
        if (week.thisWeekPercent() == null && week.previousWeekPercent() == null && areas.isEmpty()) {
            sb.append("- No routine history in the last two weeks.\n");
            return;
        }
        if (week.thisWeekPercent() != null) {
            sb.append("- Over the seven days ending yesterday, ").append(week.thisWeekPercent())
              .append("% of the routine items asked were checked");
            if (week.previousWeekPercent() != null) {
                sb.append(" (the seven days before: ").append(week.previousWeekPercent()).append("%)");
            }
            sb.append(". A skip is a choice the person made and is left out of both percentages.\n");
        } else {
            sb.append("- Nothing was asked this week; the week before, ")
              .append(week.previousWeekPercent()).append("% of the items asked were checked.\n");
        }
        for (WeekSignals.ItemPattern item : week.slipping()) {
            sb.append("- Slipping: \"").append(SecondBrainData.inline(item.name())).append("\" ")
              .append(DailyBriefingNarrator.slippingDetail(item));
        }
        for (WeekSignals.ItemPattern item : week.steady()) {
            sb.append("- Steady: \"").append(SecondBrainData.inline(item.name())).append("\" was done all ")
              .append(item.asked()).append(" times it came up this week.\n");
        }
        for (SecondBrainAreaDTO area : areas) {
            sb.append("- Life area \"").append(SecondBrainData.inline(area.name())).append("\": ")
              .append(area.percent()).append("% of its routine items checked over the last two weeks (")
              .append(area.checked()).append(" of ").append(area.asked()).append(").\n");
        }
    }

    private static void appendGoals(StringBuilder sb, List<GoalAhead> goals) {
        sb.append("GOALS\n");
        if (goals.isEmpty()) {
            sb.append("- No open goal with an end date.\n");
            return;
        }
        for (GoalAhead goal : goals) {
            String unit = SecondBrainData.inline(goal.unit());
            sb.append("- Goal \"").append(SecondBrainData.inline(goal.name())).append("\": ")
              .append(goal.percentComplete()).append("% done (")
              .append(number(goal.currentValue())).append(" of ").append(number(goal.targetValue()))
              .append(' ').append(unit).append("), ");
            switch (goal.pace()) {
                case REACHED -> sb.append("target reached but not marked as done yet.");
                case OVERDUE -> sb.append("ended ").append(Math.abs(goal.daysRemaining()))
                        .append(" days ago without reaching the target.");
                case ONE_TIME -> sb.append(goal.daysRemaining() == 0 ? "ends today" : "ends in " + goal.daysRemaining() + " days")
                        .append(". It is done once or not at all, so it has no pace to be behind on.");
                case BEHIND, ON_TRACK -> {
                    sb.append(goal.daysRemaining() == 0 ? "ends today" : "ends in " + goal.daysRemaining() + " days");
                    sb.append(goal.pace() == GoalPace.BEHIND ? ", behind pace" : ", on pace");
                    if (goal.requiredPerDay() != null) {
                        sb.append(". Reaching it takes ").append(number(goal.requiredPerDay()))
                          .append(' ').append(unit).append(" a day from today on");
                    }
                    sb.append('.');
                }
            }
            sb.append('\n');
        }
    }

    private static void appendMood(StringBuilder sb, WeekSignals week) {
        sb.append("MOOD (levels only, 1 awful to 5 great)\n");
        if (week.moodAverage() == null && week.previousMoodAverage() == null) {
            sb.append("- No mood logged in the last two weeks.\n");
            return;
        }
        if (week.moodAverage() != null) {
            sb.append("- This week averaged ").append(number(week.moodAverage()))
              .append(" over ").append(week.moodDaysLogged()).append(" days logged.\n");
        }
        if (week.previousMoodAverage() != null) {
            sb.append("- The week before averaged ").append(number(week.previousMoodAverage())).append(".\n");
        }
    }

    private void appendCalendar(StringBuilder sb, UUID userId, LocalDate today) {
        sb.append("CALENDAR (open tasks: the next three weeks, and the overdue ones)\n");
        List<CalendarTask> tasks = new ArrayList<>(calendarTaskRepository
                .findByUserIdAndCompletedAtIsNullAndTaskDateLessThanEqualOrderByTaskDateDescCreatedAtDesc(
                        userId, today.plusDays(CALENDAR_AHEAD_DAYS), Limit.of(MAX_CALENDAR_TASKS)));
        if (tasks.isEmpty()) {
            sb.append("- Nothing open.\n");
            return;
        }
        tasks.sort(Comparator.comparing(CalendarTask::getTaskDate));
        for (CalendarTask task : tasks) {
            sb.append("- \"").append(SecondBrainData.inline(task.getTitle())).append("\": ")
              .append(when(task.getTaskDate(), today)).append(".\n");
        }
    }

    /** A day as a distance from today, with the weekday where it helps. Never an ISO date. */
    private static String when(LocalDate day, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, day);
        if (days < 0) {
            return "overdue by " + (-days) + (days == -1 ? " day" : " days");
        }
        if (days == 0) {
            return "today";
        }
        if (days == 1) {
            return "tomorrow";
        }
        return "in " + days + " days, on a "
                + day.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    private void appendNotebook(StringBuilder sb, UUID userId) {
        sb.append("NOTEBOOK (study topics, titles and progress only)\n");
        ProgressGraph graph = notebookProgressService.graphFor(userId);
        // An archived topic is put away: it is not what the person is working on (V54).
        List<NotebookPage> topics = graph.pages().stream()
                .filter(NotebookPage::isTopic)
                .filter(t -> !t.archived())
                .sorted(Comparator.comparing(NotebookPage::getUpdatedAt).reversed())
                .limit(MAX_TOPICS)
                .toList();
        if (topics.isEmpty()) {
            sb.append("- No study topic.\n");
            return;
        }
        for (NotebookPage topic : topics) {
            sb.append("- \"").append(SecondBrainData.inline(topic.getTitle())).append("\": ");
            // A topic with no board counts as its own single leaf, which is not a subtopic.
            if (!graph.hasBoard(topic.getId())) {
                sb.append("no subtopics yet.\n");
            } else {
                ProgressDTO progress = graph.progressOf(topic.getId());
                sb.append(progress.done()).append(" of ").append(progress.total()).append(" subtopics done.\n");
            }
        }
    }

    private void appendIdeas(StringBuilder sb, UUID userId) {
        sb.append("IDEAS (the most recent notes on the ideas board, newest first)\n");
        List<QuickNote> notes = quickNoteRepository
                .findByUserIdAndArchivedAtIsNullOrderByCreatedAtDescIdAsc(userId, Limit.of(MAX_IDEAS));
        if (notes.isEmpty()) {
            sb.append("- The board is empty.\n");
            return;
        }
        for (QuickNote note : notes) {
            sb.append("- \"").append(SecondBrainData.inline(note.getText())).append("\"\n");
        }
    }

    private static void appendFacts(StringBuilder sb, List<SecondBrainFactDTO> facts) {
        sb.append("PROFILE (what the person told Beyou about themselves)\n");
        if (facts.isEmpty()) {
            sb.append("- Nothing yet.\n");
            return;
        }
        for (SecondBrainFactDTO fact : facts) {
            sb.append("- ").append(factLabel(fact.kind())).append(": ")
              .append(SecondBrainData.inline(fact.text())).append('\n');
        }
    }

    /**
     * One line of the person's own words under a heading that says what they are. Nothing at
     * all when there is no intention: the section exists to be acted on, and "none" gives a
     * model nothing to act on.
     */
    private static void appendIntention(StringBuilder sb, String heading, String intention) {
        String text = SecondBrainData.inline(intention);
        if (text.isEmpty()) {
            return;
        }
        sb.append(heading).append('\n').append("- \"").append(text).append("\"\n");
    }

    private static void appendNotes(StringBuilder sb, List<SecondBrainNotes.Subject> subjects, LocalDate today,
                                    ZoneId zone) {
        sb.append("NOTES (what the person told Beyou about their things: the newest few of each, oldest first)\n");
        if (subjects.isEmpty()) {
            sb.append("- Nothing yet.\n");
            return;
        }
        for (SecondBrainNotes.Subject subject : subjects) {
            sb.append("- ").append(subjectLabel(subject)).append(": ");
            for (int i = 0; i < subject.notes().size(); i++) {
                SecondBrainNote note = subject.notes().get(i);
                if (i > 0) {
                    sb.append("; ");
                }
                sb.append(daysAgo(note.getCreatedAt().atZone(zone).toLocalDate(), today)).append(" \"")
                  .append(SecondBrainData.inline(note.getText())).append('"');
            }
            sb.append(".\n");
        }
    }

    private static String subjectLabel(SecondBrainNotes.Subject subject) {
        String name = "\"" + SecondBrainData.inline(subject.name()) + "\"";
        if (subject.formerType() != null) {
            return name + ", " + SecondBrainAi.label(subject.formerType()) + " that was deleted";
        }
        return switch (subject.type()) {
            case HABIT -> "Habit " + name;
            case GOAL -> "Goal " + name;
            case ROUTINE -> "Routine " + name;
            case CATEGORY -> "Life area " + name;
            case LOOSE -> name + ", a life area that was deleted";
        };
    }

    /** When a note was written, as a distance from today. Never an ISO date. */
    private static String daysAgo(LocalDate day, LocalDate today) {
        long days = ChronoUnit.DAYS.between(day, today);
        if (days <= 0) {
            return "today";
        }
        return days == 1 ? "yesterday" : days + " days ago";
    }

    /** How much of one answer the overview is shown. An answer can run to 2000 characters. */
    static final int ANSWER_EXCERPT = 300;

    /**
     * The person's latest answers as a section of the overview's data. They say what the
     * numbers cannot: why a week went the way it did, in the person's own words.
     */
    public static String recentAnswers(List<SecondBrainQuestionDTO> answered) {
        StringBuilder sb = new StringBuilder("RECENT ANSWERS (what the person told Beyou, newest first)\n");
        if (answered.isEmpty()) {
            return sb.append("- None yet.\n").toString();
        }
        for (SecondBrainQuestionDTO question : answered) {
            sb.append("- Asked \"").append(SecondBrainData.inline(question.text())).append("\", answered \"")
              .append(SecondBrainStore.truncate(SecondBrainData.inline(question.answer()), ANSWER_EXCERPT))
              .append("\"\n");
        }
        return sb.toString();
    }

    /**
     * The profile as the assistant chat reads it: one line per fact, oldest first. Empty for
     * an empty profile, so the caller decides how to say "nothing yet".
     *
     * <p>Every line goes through {@link SecondBrainData#inline}: a fact is something a person
     * typed, and it must stay one line of a list wherever it is quoted.
     */
    public static String profileLines(List<SecondBrainFactDTO> facts) {
        StringBuilder sb = new StringBuilder();
        for (SecondBrainFactDTO fact : facts) {
            String text = SecondBrainData.inline(fact.text());
            if (text.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("- ").append(factLabel(fact.kind())).append(": ").append(text);
        }
        return sb.toString();
    }

    static String factLabel(SecondBrainFactKind kind) {
        return switch (kind) {
            case OBJECTIVE -> "Objective";
            case LIKE -> "Likes";
            case ABOUT -> "About them";
        };
    }

    private static String number(double value) {
        return SecondBrainLines.number(value);
    }
}
