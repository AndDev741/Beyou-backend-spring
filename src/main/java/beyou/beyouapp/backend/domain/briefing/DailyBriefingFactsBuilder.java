package beyou.beyouapp.backend.domain.briefing;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.domain.briefing.dto.GoalAhead;
import beyou.beyouapp.backend.domain.briefing.dto.GoalPace;
import beyou.beyouapp.backend.domain.briefing.dto.OpenItem;
import beyou.beyouapp.backend.domain.briefing.dto.RecoveryWindow;
import beyou.beyouapp.backend.domain.briefing.dto.StudyAhead;
import beyou.beyouapp.backend.domain.briefing.dto.TodayAhead;
import beyou.beyouapp.backend.domain.briefing.dto.YesterdayRecap;
import beyou.beyouapp.backend.domain.checkday.UserStreakService;
import beyou.beyouapp.backend.domain.common.CheckXpCalculator;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.focus.FocusCycleRepository;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.goal.GoalRepository;
import beyou.beyouapp.backend.domain.goal.GoalStatus;
import beyou.beyouapp.backend.domain.mood.MoodService;
import beyou.beyouapp.backend.domain.mood.dto.MoodEntryResponseDTO;
import beyou.beyouapp.backend.domain.notebook.cycle.BlockMode;
import beyou.beyouapp.backend.domain.notebook.cycle.StudyCycleService;
import beyou.beyouapp.backend.domain.notebook.cycle.dto.StudyTodayCycleDTO;
import beyou.beyouapp.backend.domain.notebook.cycle.dto.StudyTodayDTO;
import beyou.beyouapp.backend.domain.notebook.cycle.dto.TodayEntryDTO;
import beyou.beyouapp.backend.domain.routine.schedule.ScheduledOnDayResolver;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshotRepository;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotCheck;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;
import beyou.beyouapp.backend.domain.routine.snapshot.XpDecayCalculator;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.DiaryRoutine;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.DiaryRoutineRepository;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserLanguage;
import lombok.RequiredArgsConstructor;

/**
 * Everything in a briefing that is a fact rather than a phrasing.
 *
 * <p>This class exists because of one decision: <b>the model never computes anything the
 * user can see</b>. Percentages, days remaining, streak standing, what a late check still
 * pays — all of it is derived here, from the same rows the rest of the app reads, and the
 * generated prose is handed the results rather than the raw account.
 *
 * <p>What that buys is not tidiness. A free-tier model asked to work out which goals are at
 * risk gets the arithmetic wrong, invents goals that are not there, and answers differently
 * each morning for identical data. Deriving it here means the numbers on screen are always
 * right, and it means a morning where the LLM endpoint is down still produces a usable
 * dialog instead of an empty one.
 *
 * <p>Recomputed on every read and never cached. The user can change these numbers from
 * inside the dialog — checking a forgotten habit moves the counts underneath — so a cached
 * copy would need invalidating from every check path, which is a worse trade than a handful
 * of indexed queries.
 */
@Component
@RequiredArgsConstructor
public class DailyBriefingFactsBuilder {

    /**
     * How far back a retroactive check is still accepted, mirroring
     * {@code RoutineSnapshotScheduler.MAX_BACKFILL_DAYS}.
     *
     * <p>Duplicated as a constant rather than imported because the scheduler's copy is
     * private, and left deliberately equal: a dialog offering a check for a day the snapshot
     * job will refuse is a lie, the same one {@code EngagementNudgeService.backfillDays}
     * guards against on the mail side.
     */
    public static final int BACKFILL_DAYS = 7;

    /**
     * How many approaching goals the panel carries.
     *
     * <p>Three, because the page has a carousel bullet under it and a list that scrolls is a
     * list nobody finishes. Someone tracking twelve goals is served by the goals screen,
     * not by a morning dialog.
     */
    public static final int MAX_GOALS_AHEAD = 3;

    /**
     * How close to its end date a goal has to be before the briefing mentions it.
     *
     * <p>Fourteen days is roughly the horizon at which a goal stops being something you
     * will get to and starts being something you have to plan around. Shorter and a
     * long-term goal never appears until it is already lost; longer and every goal is
     * always "approaching", which means none of them is.
     */
    public static final int GOAL_HORIZON_DAYS = 14;

    /**
     * How many days of history the narrator's signals are read from: this week and the one
     * before it, so "better than last week" is a comparison and not a guess.
     *
     * <p>Widens the one snapshot query rather than adding a second. The retroactive window
     * is the most recent seven of these days and is filtered out of the same list.
     */
    public static final int SIGNAL_DAYS = 14;

    /** How many slipping or steady items the prompt names. More than three is a list. */
    static final int MAX_PATTERNS = 3;

    /**
     * How many times an item has to have come up before "done every time" says anything.
     * Two out of two is luck; four out of four is a habit holding.
     */
    static final int STEADY_MIN_TIMES = 4;

    /**
     * Percentage points a goal may trail its straight line before it counts as behind.
     *
     * <p>Five, so a goal one tap short on a Tuesday is not flagged. The line itself is a
     * simplification (see {@link GoalPace}), and a verdict sharper than the model it rests
     * on would be false precision.
     */
    static final int PACE_TOLERANCE_POINTS = 5;

    /** A target at or under this is a goal done once, see {@link GoalPace#ONE_TIME}. */
    static final double ONE_TIME_TARGET = 1d;

    /** How many blocks of a cycle's day the panel names. The study card has the rest. */
    static final int MAX_STUDY_ENTRIES = 3;

    private final RoutineSnapshotRepository snapshotRepository;
    private final DiaryRoutineRepository diaryRoutineRepository;
    private final GoalRepository goalRepository;
    private final FocusCycleRepository focusCycleRepository;
    private final MoodService moodService;
    private final UserStreakService userStreakService;
    private final XpDecayCalculator xpDecayCalculator;
    private final StudyCycleService studyCycleService;

    /**
     * Both halves of the facts, plus what only the narrator reads.
     *
     * @param signals the two-week patterns behind the prose. Never serialized; see
     *                {@link WeekSignals} for why
     */
    public record Facts(YesterdayRecap yesterday, TodayAhead today, WeekSignals signals) {

        /** The account's own day these facts describe. */
        public LocalDate date() {
            return yesterday.date().plusDays(1);
        }
    }

    /**
     * @param user  the account, already loaded
     * @param today the account's own day, resolved by the caller through
     *              {@code UserDateResolver} so that this stays testable against a fixed date
     */
    @Transactional(readOnly = true)
    public Facts build(User user, LocalDate today) {
        LocalDate yesterday = today.minusDays(1);
        LocalDate windowStart = yesterday.minusDays(BACKFILL_DAYS - 1L);
        LocalDate signalStart = yesterday.minusDays(SIGNAL_DAYS - 1L);

        // One query for two weeks, checks included. Asking day by day would be fourteen
        // round trips on the request that opens the dashboard. The retroactive window is
        // the recent half of the same list, and it is filtered rather than queried again so
        // that the recovery panel can never read a day the check path would refuse.
        List<RoutineSnapshot> fortnight = snapshotRepository
                .findAllByUserIdAndSnapshotDateBetweenOrderBySnapshotDateAsc(
                        user.getId(), signalStart, yesterday);
        List<RoutineSnapshot> window = fortnight.stream()
                .filter(s -> !s.getSnapshotDate().isBefore(windowStart))
                .toList();

        // Levels only, reduced on the line that reads them. The response DTO carries the
        // journal text too, and nothing past this point has any business holding it.
        Map<LocalDate, Integer> moods = new HashMap<>();
        for (MoodEntryResponseDTO entry : moodService.getRange(user, signalStart, yesterday)) {
            moods.put(entry.date(), entry.mood());
        }

        return new Facts(
                buildYesterday(user, yesterday, window, moods.get(yesterday)),
                buildToday(user, today, window, yesterday),
                buildSignals(fortnight, moods, yesterday));
    }

    // ---- yesterday ----

    private YesterdayRecap buildYesterday(User user, LocalDate yesterday,
                                          List<RoutineSnapshot> window, Integer moodLevel) {
        List<RoutineSnapshot> snapshots = window.stream()
                .filter(s -> yesterday.equals(s.getSnapshotDate()))
                .toList();

        StudyCycleService.DayRecap study = studyCycleService.recap(user, yesterday);

        if (snapshots.isEmpty()) {
            // No snapshot means no routine covered the day, so nothing was asked of the
            // user. Deliberately not rendered as a failure anywhere downstream: the clients
            // read hadRoutine=false and say so, and worthShowing() treats it as silence.
            //
            // It is also, briefly, what a user sees between midnight and the hour-0 pass in
            // their timezone. That window is under a minute and forcing snapshot creation
            // from a read path is a far larger change than it deserves.
            return new YesterdayRecap(yesterday, false, false, 0, 0, 0d, List.of(), 0,
                    moodLevel, study.minutes(), study.conceptsUnderstood());
        }

        int done = 0;
        int skipped = 0;
        double xp = 0d;
        List<OpenItem> open = new ArrayList<>();

        for (RoutineSnapshot snapshot : snapshots) {
            for (SnapshotCheck check : snapshot.getChecks()) {
                if (check.isChecked()) {
                    done++;
                    xp += check.getXpGenerated();
                } else if (check.isSkipped()) {
                    skipped++;
                } else {
                    open.add(toOpenItem(user, snapshot, check));
                }
            }
        }

        // A day is complete when every snapshot of it is. SnapshotCheckService already
        // decided that under the account's ConstanceConfiguration, so nothing here
        // re-derives it — re-deriving would mean a second opinion that can disagree.
        boolean complete = snapshots.stream().allMatch(RoutineSnapshot::isCompleted);

        return new YesterdayRecap(yesterday, true, complete, done, skipped, xp,
                List.copyOf(open),
                focusCycleRepository.findDay(user.getId(), yesterday).size(),
                moodLevel, study.minutes(), study.conceptsUnderstood());
    }

    // ---- today ----

    private TodayAhead buildToday(User user, LocalDate today, List<RoutineSnapshot> window,
                                  LocalDate yesterday) {
        List<DiaryRoutine> routines = diaryRoutineRepository.findAllByUserId(user.getId());

        int scheduledItems = 0;
        boolean scheduledToday = false;
        for (DiaryRoutine routine : routines) {
            // runsOn, and only today's items counted: an item limited to other days is not
            // part of today's routine and the panel must not promise it.
            if (!ScheduledOnDayResolver.runsOn(routine, today)) {
                continue;
            }
            scheduledToday = true;
            scheduledItems += countItems(routine, today);
        }

        UserStreakService.UserStreak streak = userStreakService.streakOf(user, today);
        List<Goal> openGoals = openGoals(user);

        return new TodayAhead(
                scheduledItems,
                scheduledToday,
                streak.currentStreak(),
                user.getMaxConstance() == null ? 0 : user.getMaxConstance(),
                goalsApproaching(openGoals, today),
                recoveryWindow(user, window, yesterday, today),
                goalsAhead(openGoals, today),
                studyAhead(user, today));
    }

    /**
     * The study cycles with minutes on the day, each with the first blocks of its slice. Read
     * through {@link StudyCycleService#todayPreview}, the same slice the notebook's card shows,
     * but without fixing any concept: this runs in a read-only transaction and a briefing must not
     * be the request that writes the cycle.
     *
     * <p>The title is the one place the server words something for this panel: "Entender X" or
     * "Understand X" for a GOAL block with a concept, in the account's language, because the
     * clients print it as it comes.
     */
    private List<StudyAhead> studyAhead(User user, LocalDate today) {
        StudyTodayDTO preview = studyCycleService.todayPreview(user, today);
        boolean portuguese = "pt".equals(UserLanguage.forPrompt(user));
        List<StudyAhead> out = new ArrayList<>();
        for (StudyTodayCycleDTO cycle : preview.cycles()) {
            List<StudyAhead.Entry> entries = cycle.entries().stream()
                    .filter(entry -> !entry.doneToday())
                    .limit(MAX_STUDY_ENTRIES)
                    .map(entry -> new StudyAhead.Entry(studyTitle(entry, portuguese), entry.mode(),
                            entry.minutesToday()))
                    .toList();
            out.add(new StudyAhead(cycle.name(), cycle.startTime(), cycle.dayMinutes(), entries));
        }
        return out;
    }

    private static String studyTitle(TodayEntryDTO entry, boolean portuguese) {
        if (entry.mode() == BlockMode.GOAL && entry.target() != null) {
            return (portuguese ? "Entender " : "Understand ") + entry.target().title();
        }
        return entry.topic() == null ? "" : entry.topic().title();
    }

    /**
     * How many habits and tasks a routine holds, across every section.
     *
     * <p>Walked by hand rather than through {@code DiaryRoutine.listItems()}, which throws on
     * anything but a LIST routine — it exists to give a list its single section's items in
     * drag order, and a DAILY routine has several sections and no such order. Counting is a
     * different question from ordering and works for both shapes.
     */
    private static int countItems(DiaryRoutine routine, LocalDate day) {
        return (int) ScheduledOnDayResolver.itemsOf(routine).stream()
                .filter(item -> ScheduledOnDayResolver.itemActiveOn(item, day))
                .count();
    }

    /**
     * Every goal still in play: not completed, and not archived (put away means not on
     * today's mind). Read once and shared by both goal lists below.
     */
    private List<Goal> openGoals(User user) {
        return openGoals(goalRepository.findAllByUserId(user.getId()).orElseGet(List::of));
    }

    /** The filter of {@link #openGoals(User)} over goals the caller already read. */
    private static List<Goal> openGoals(List<Goal> goals) {
        return goals.stream()
                .filter(goal -> goal.getStatus() != GoalStatus.COMPLETED)
                .filter(goal -> !Boolean.TRUE.equals(goal.getComplete()))
                .filter(goal -> goal.getArchivedAt() == null)
                .filter(goal -> goal.getEndDate() != null)
                .toList();
    }

    /**
     * Goals near their end date, soonest first, for the app builds already installed.
     *
     * <p>Goals whose end date is further off than {@link #GOAL_HORIZON_DAYS} are left out.
     * Overdue goals are kept: a goal whose date has passed with the target unmet is worth
     * saying, and hiding it because the number went negative would be the panel lying by
     * omission. Unchanged since it shipped; {@link #goalsAhead} is what current clients read.
     */
    private List<GoalAhead> goalsApproaching(List<Goal> openGoals, LocalDate today) {
        return openGoals.stream()
                .filter(goal -> ChronoUnit.DAYS.between(today, goal.getEndDate()) <= GOAL_HORIZON_DAYS)
                .sorted(Comparator.comparing(Goal::getEndDate))
                .limit(MAX_GOALS_AHEAD)
                .map(goal -> toGoalAhead(goal, today))
                .toList();
    }

    /**
     * The goals the user is heading toward, closest to their end date on either side.
     *
     * <p>No horizon, which is the point of this list: somebody whose goals all end in
     * March still has somewhere they are going, and the morning panel is where that gets
     * said. Sorted by distance from today in either direction rather than by end date, so a
     * goal two days overdue sits beside one due in two days. On a tie the upcoming goal goes
     * first, since that one can still be made.
     *
     * <p>A goal overdue by more than {@link #GOAL_HORIZON_DAYS} goes to the back whatever
     * its distance. By then it has been left, not missed, and ranking it by distance would
     * let something abandoned two months ago push out a goal the user is working toward in
     * three. It still fills a slot nothing else wants.
     */
    private List<GoalAhead> goalsAhead(List<Goal> openGoals, LocalDate today) {
        return ranked(openGoals, today).stream().limit(MAX_GOALS_AHEAD).toList();
    }

    /** Every open goal with its pace, in the order {@link #goalsAhead} ranks them. No cap. */
    private List<GoalAhead> ranked(List<Goal> openGoals, LocalDate today) {
        Comparator<Goal> staleLast = Comparator.comparing(
                goal -> ChronoUnit.DAYS.between(today, goal.getEndDate()) < -GOAL_HORIZON_DAYS);
        Comparator<Goal> byDistance = Comparator.comparingLong(
                goal -> Math.abs(ChronoUnit.DAYS.between(today, goal.getEndDate())));
        Comparator<Goal> upcomingFirst = Comparator.comparing(
                goal -> goal.getEndDate().isBefore(today));
        return openGoals.stream()
                .sorted(staleLast.thenComparing(byDistance).thenComparing(upcomingFirst)
                        .thenComparing(Goal::getEndDate))
                .map(goal -> toGoalAhead(goal, today))
                .toList();
    }

    /**
     * Every open goal with an end date and its pace, ranked the way {@link #goalsAhead} ranks
     * them and not cut to {@link #MAX_GOALS_AHEAD}, from goals the caller already read.
     *
     * <p>For Second Brain. Its page shows the first {@link #MAX_GOALS_AHEAD} of this list, which
     * is exactly the briefing's {@code goalsAhead}, and its weekly review names every goal that
     * is behind. Taking the goals as a parameter lets it read them once for both.
     */
    public List<GoalAhead> openGoalsRanked(List<Goal> goals, LocalDate today) {
        return ranked(openGoals(goals), today);
    }

    private GoalAhead toGoalAhead(Goal goal, LocalDate today) {
        double target = goal.getTargetValue() == null ? 0d : goal.getTargetValue();
        double current = goal.getCurrentValue() == null ? 0d : goal.getCurrentValue();
        // Guarded, and not because a zero target is expected: goalBox.tsx carried this exact
        // division as a bug until it was fixed, and the same expression on the server would
        // be the same bug with a 500 attached.
        int percent = target > 0
                ? (int) Math.min(100, Math.round(current / target * 100))
                : 0;
        long daysRemaining = ChronoUnit.DAYS.between(today, goal.getEndDate());
        double remaining = Math.max(0d, target - current);
        boolean reached = target > 0 && remaining == 0d;
        int expected = expectedPercent(goal.getStartDate(), goal.getEndDate(), today);

        GoalPace pace;
        if (reached) {
            pace = GoalPace.REACHED;
        } else if (daysRemaining < 0) {
            pace = GoalPace.OVERDUE;
        } else if (target > 0 && target <= ONE_TIME_TARGET) {
            pace = GoalPace.ONE_TIME;
        } else if (percent + PACE_TOLERANCE_POINTS < expected) {
            pace = GoalPace.BEHIND;
        } else {
            pace = GoalPace.ON_TRACK;
        }

        // Today counts as one of the days left, so a goal due today asks for the whole
        // remainder today rather than dividing by zero.
        // A one-time goal has no rate either: "0.1 interviews a day" is what the clients turned
        // into "3 interviews a month" for one interview due in fifteen days.
        Double perDay = (daysRemaining < 0 || reached || target <= 0 || pace == GoalPace.ONE_TIME)
                ? null
                : roundOneDecimal(remaining / (daysRemaining + 1));

        return new GoalAhead(goal.getId(), goal.getName(), goal.getIconId(),
                current, target, goal.getUnit(), goal.getEndDate(),
                daysRemaining, percent, remaining, perDay, expected, pace);
    }

    /**
     * Where a straight line from start to end says the goal should be by today, 0 to 100.
     *
     * <p>Counts today as elapsed, the same way {@code requiredPerDay} counts it as still
     * available: the morning panel speaks for the whole of the day it opens on. A goal whose
     * start is after its end, which the API does not prevent, reads as fully elapsed rather
     * than throwing.
     */
    static int expectedPercent(LocalDate start, LocalDate end, LocalDate today) {
        if (start == null || end == null) {
            return 0;
        }
        long span = ChronoUnit.DAYS.between(start, end) + 1;
        if (span <= 0) {
            return 100;
        }
        long elapsed = ChronoUnit.DAYS.between(start, today) + 1;
        long clamped = Math.max(0, Math.min(span, elapsed));
        return (int) Math.round(clamped * 100d / span);
    }

    private static double roundOneDecimal(double value) {
        return Math.round(value * 10d) / 10d;
    }

    /**
     * Days older than yesterday that still have something open and are still inside the
     * window.
     *
     * <p>Null when there is nothing there, so the clients render no affordance at all rather
     * than an empty accordion. Yesterday is excluded on purpose: it is the left panel's own
     * subject, and listing it twice would make the dialog look like it is nagging.
     */
    private RecoveryWindow recoveryWindow(User user, List<RoutineSnapshot> window,
                                          LocalDate yesterday, LocalDate today) {
        List<OpenItem> older = new ArrayList<>();
        for (RoutineSnapshot snapshot : window) {
            if (!snapshot.getSnapshotDate().isBefore(yesterday)) {
                continue;
            }
            for (SnapshotCheck check : snapshot.getChecks()) {
                if (!check.isChecked() && !check.isSkipped()) {
                    older.add(toOpenItem(user, snapshot, check));
                }
            }
        }
        if (older.isEmpty()) {
            return null;
        }

        older.sort(Comparator.comparing(OpenItem::date));
        LocalDate oldest = older.get(0).date();

        // The day that stops being recoverable after today is the window's lower bound,
        // the same arithmetic NudgeEligibility.expiringWindow uses. One means tonight.
        LocalDate expiringAfterToday = yesterday.minusDays(BACKFILL_DAYS - 1L);
        long daysUntilExpiry = Math.max(0, ChronoUnit.DAYS.between(expiringAfterToday, oldest) + 1);

        // What a check on the oldest open day actually pays under THIS account's strategy.
        // A panel quoting the undecayed value would be promising XP the check will not give.
        int remainingXpPercent = (int) Math.round(
                xpDecayCalculator.calculateDecayedXp(100d, user.getXpDecayStrategy(), oldest, today));

        return new RecoveryWindow(oldest, daysUntilExpiry, remainingXpPercent, List.copyOf(older));
    }

    // ---- signals, for the narrator only ----

    /**
     * Two weeks of snapshots, read for what they say rather than for what is still open.
     *
     * <p>Skips are left out of every count here, on both sides of the fraction. A skip is
     * the user answering "not today", and counting it as asked-but-not-done would turn a
     * deliberate choice into a miss the narrator then comments on.
     *
     * <p>Items still open this week are counted as not checked, even though most of them can
     * still be checked from the dialog. That is the honest reading of the week as it stands
     * when the prose is written, and the prose is only ever about a pattern, never about
     * whether one particular item is still open.
     *
     * <p>Public and static because Second Brain reads the same two weeks the same way. It passes
     * its own snapshot list and mood levels, each empty when the person switched that source off.
     */
    public static WeekSignals buildSignals(List<RoutineSnapshot> fortnight, Map<LocalDate, Integer> moods,
                                           LocalDate yesterday) {
        LocalDate weekStart = yesterday.minusDays(6);
        List<RoutineSnapshot> thisWeek = fortnight.stream()
                .filter(s -> !s.getSnapshotDate().isBefore(weekStart))
                .toList();
        List<RoutineSnapshot> lastWeek = fortnight.stream()
                .filter(s -> s.getSnapshotDate().isBefore(weekStart))
                .toList();

        List<WeekSignals.ItemPattern> patterns = tallyItems(thisWeek).stream()
                .map(ItemTally::pattern)
                .toList();

        List<WeekSignals.ItemPattern> slipping = patterns.stream()
                .filter(DailyBriefingFactsBuilder::isSlipping)
                .sorted(MOST_MISSED_FIRST)
                .limit(MAX_PATTERNS)
                .toList();
        List<WeekSignals.ItemPattern> steady = patterns.stream()
                .filter(DailyBriefingFactsBuilder::isSteady)
                .sorted(MOST_ASKED_FIRST)
                .limit(MAX_PATTERNS)
                .toList();

        int moodDays = (int) moods.keySet().stream()
                .filter(day -> !day.isBefore(weekStart) && !day.isAfter(yesterday))
                .count();

        return new WeekSignals(
                completionPercent(thisWeek),
                completionPercent(lastWeek),
                slipping,
                steady,
                averageMood(moods, weekStart, yesterday),
                averageMood(moods, weekStart.minusDays(7), weekStart.minusDays(1)),
                moodDays);
    }

    /**
     * One routine item across some days, with what tells it apart from the others.
     *
     * @param key     {@link #itemKey}, the same on every day the item came up
     * @param type    habit or task
     * @param itemId  the habit's or the task's id when the snapshot kept it, null otherwise
     * @param pattern its name and counts over those days
     */
    public record ItemTally(String key, SnapshotItemType type, UUID itemId, WeekSignals.ItemPattern pattern) {}

    /**
     * What identifies a routine item from one day to the next: the live habit or task when the
     * snapshot kept its id, the name otherwise. A habit that sits in two routines is one item.
     */
    public static String itemKey(SnapshotCheck check) {
        return check.getOriginalItemId() != null
                ? check.getItemType() + ":" + check.getOriginalItemId()
                : check.getItemType() + ":name:" + check.getItemName();
    }

    /**
     * Every item of these snapshots with its counts, in the order each first came up.
     *
     * <p>Snapshots arrive oldest first, so the name kept is the most recent one, which is what
     * the user calls it now. Every time an item came up counts, skips included: a percentage
     * leaves skips out because one skip is a choice, but these counts feed the slipping and
     * steady lists, which look for patterns, and an item skipped day after day is a habit being
     * dropped.
     *
     * <p>Public and static, like {@link #buildSignals}: Second Brain counts its weeks and its
     * drift with this, so an item is the same item on its page as in the morning dialog.
     */
    public static List<ItemTally> tallyItems(List<RoutineSnapshot> snapshots) {
        // [asked, checked, skipped]
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, SnapshotCheck> latest = new HashMap<>();
        for (RoutineSnapshot snapshot : snapshots) {
            for (SnapshotCheck check : snapshot.getChecks()) {
                String key = itemKey(check);
                int[] tally = counts.computeIfAbsent(key, k -> new int[3]);
                tally[0]++;
                if (check.isChecked()) {
                    tally[1]++;
                } else if (check.isSkipped()) {
                    tally[2]++;
                }
                latest.put(key, check);
            }
        }
        return counts.entrySet().stream()
                .map(e -> {
                    SnapshotCheck check = latest.get(e.getKey());
                    return new ItemTally(e.getKey(), check.getItemType(), check.getOriginalItemId(),
                            new WeekSignals.ItemPattern(check.getItemName(),
                                    e.getValue()[0], e.getValue()[1], e.getValue()[2]));
                })
                .toList();
    }

    /**
     * Slipping: not done at least twice, and on at least half the times it came up. Both
     * conditions, because one miss in two is noise and two misses in fourteen are fine.
     *
     * <p>The one definition of slipping. The briefing's narrator, Second Brain's routine block,
     * its weekly review and its drift list all call this, so none of them can disagree about
     * whether the same week of the same item is slipping.
     */
    public static boolean isSlipping(WeekSignals.ItemPattern pattern) {
        return pattern.missed() >= 2 && pattern.missed() * 2 >= pattern.asked();
    }

    /** Steady: done every time over at least {@link #STEADY_MIN_TIMES}, so one skip takes an item off. */
    public static boolean isSteady(WeekSignals.ItemPattern pattern) {
        return pattern.asked() >= STEADY_MIN_TIMES && pattern.missed() == 0;
    }

    /** How a slipping list is ordered: the most misses first, then by name. */
    public static final Comparator<WeekSignals.ItemPattern> MOST_MISSED_FIRST =
            Comparator.comparingInt(WeekSignals.ItemPattern::missed).reversed()
                    .thenComparing(WeekSignals.ItemPattern::name);

    /** How a steady list is ordered: the most times first, then by name. */
    public static final Comparator<WeekSignals.ItemPattern> MOST_ASKED_FIRST =
            Comparator.comparingInt(WeekSignals.ItemPattern::asked).reversed()
                    .thenComparing(WeekSignals.ItemPattern::name);

    /** Checked over asked, skips out of both. Null when nothing was asked at all. */
    private static Integer completionPercent(List<RoutineSnapshot> snapshots) {
        int asked = 0;
        int checked = 0;
        for (RoutineSnapshot snapshot : snapshots) {
            for (SnapshotCheck check : snapshot.getChecks()) {
                if (check.isSkipped()) {
                    continue;
                }
                asked++;
                if (check.isChecked()) {
                    checked++;
                }
            }
        }
        return percent(checked, asked);
    }

    /**
     * A completion percentage: what was checked over what was asked and not skipped, rounded.
     * Null when nothing was asked, because zero of zero is not zero percent.
     *
     * <p>The one rounding every routine percentage goes through, here and in Second Brain.
     *
     * @param answered times asked with the skips already taken out
     */
    public static Integer percent(int checked, int answered) {
        return answered <= 0 ? null : (int) Math.round(checked * 100d / answered);
    }

    /** The mean of the levels logged from {@code from} to {@code to}, one decimal, null with none. */
    public static Double averageMood(Map<LocalDate, Integer> moods, LocalDate from, LocalDate to) {
        List<Integer> levels = moods.entrySet().stream()
                .filter(e -> !e.getKey().isBefore(from) && !e.getKey().isAfter(to))
                .map(Map.Entry::getValue)
                .toList();
        if (levels.isEmpty()) {
            return null;
        }
        double mean = levels.stream().mapToInt(Integer::intValue).average().orElse(0d);
        return roundOneDecimal(mean);
    }

    // ---- shared ----

    private OpenItem toOpenItem(User user, RoutineSnapshot snapshot, SnapshotCheck check) {
        // Exactly what SnapshotCheckService.checkSnapshotItem will compute when this item is
        // actually checked: the same base, the same strategy, the same two dates, and a zero
        // streak bonus because a late check has already broken the run. If the two ever
        // disagree the user is told one number and paid another.
        double base = CheckXpCalculator.calculate(check.getDifficulty(), check.getImportance(), 0);
        // UserDateResolver.today(user), NOT the `today` this builder was asked about. They are
        // the same value for every real request — the endpoint resolves the date the same way
        // — but the decay's second argument has to be whatever the CHECK PATH will read when
        // the user taps, and that path has only one source for it. Passing the briefed date
        // instead would make the advertised number drift from the paid one the moment a caller
        // asked about any day but the current one.
        double xpNow = xpDecayCalculator.calculateDecayedXp(
                base, user.getXpDecayStrategy(), snapshot.getSnapshotDate(),
                UserDateResolver.today(user));

        return new OpenItem(
                snapshot.getId(),
                check.getId(),
                snapshot.getSnapshotDate(),
                snapshot.getRoutine() != null ? snapshot.getRoutine().getId() : null,
                snapshot.getRoutineName(),
                check.getItemType(),
                check.getItemName(),
                check.getItemIconId(),
                check.getSectionName(),
                xpNow);
    }
}
