package beyou.beyouapp.backend.domain.secondbrain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotCheck;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.AreaCount;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Live;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.LiveItem;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Tally;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainPatternDTO;

/**
 * What eight closed weeks show that one week cannot: a habit that dies on Mondays, one that is
 * fading, a life area that is coming back.
 *
 * <p>Every threshold a pattern is decided by is a constant of this class and is used nowhere
 * else. They are judgement calls made without production data to tune them against, so expect
 * to move them, and move them here.
 *
 * <p>Computed from numbers on every read and never stored. No model is involved: a model reads
 * these as finished facts ({@link SecondBrainLines}), it does not find them.
 *
 * <p>The window is the eight closed weeks ending with the last closed one. "Earlier half" is its
 * first four weeks, "later half" its last four. The current week is left out on purpose: half a
 * week reads as a fall every Wednesday.
 */
final class SecondBrainPatterns {

    /** How many patterns the page carries. More than a handful is a report, not an insight. */
    static final int MAX = 6;

    /** WEEKDAY_MISS: times the item has to have come up on the weekday. */
    static final int WEEKDAY_MIN_TIMES = 3;
    /** WEEKDAY_MISS: times it was not done on that weekday. Fewer is a bad week, not a pattern. */
    static final int WEEKDAY_MIN_MISSED = 3;
    /** WEEKDAY_MISS: share of that weekday's times it was not done, in percent. */
    static final int WEEKDAY_MIN_MISSED_PERCENT = 60;
    /** WEEKDAY_MISS: times it came up on the other weekdays, so there is something to compare with. */
    static final int WEEKDAY_MIN_OTHER_TIMES = 3;
    /**
     * WEEKDAY_MISS: the other days' not-done rate may be at most the weekday's rate divided by
     * this. Without it an item missed everywhere would be reported as missed "on Mondays".
     */
    static final int WEEKDAY_OTHER_RATE_DIVISOR = 2;

    /** FALLING and RISING: times not skipped the item needs in each half. */
    static final int TREND_MIN_TIMES_PER_HALF = 4;
    /** FALLING and RISING: percentage points the item has to have moved between the halves. */
    static final int TREND_MIN_POINTS = 25;

    /** OFTEN_SKIPPED: times the item came up in the later half, skips included. */
    static final int SKIPPED_MIN_TIMES = 4;
    /** OFTEN_SKIPPED: share of those times it was skipped, in percent. */
    static final int SKIPPED_MIN_PERCENT = 60;

    /** LONG_STEADY: closed weeks in a row, ending with the last closed one. */
    static final int STEADY_MIN_WEEKS = 4;
    /** LONG_STEADY: times it came up over that run. A once-a-week item needs eight weeks. */
    static final int STEADY_MIN_TIMES = 8;

    /** AREA_FALLING and AREA_RISING: times not skipped the category needs in each half. */
    static final int AREA_MIN_TIMES_PER_HALF = 8;
    /** AREA_FALLING and AREA_RISING: percentage points between the halves. */
    static final int AREA_MIN_POINTS = 20;

    /** MOOD_LINK: a day at or under this level is a low-mood day. Levels run 1 to 5. */
    static final int MOOD_LOW_MAX = 2;
    /** MOOD_LINK: a day at or over this level is a good-mood day. */
    static final int MOOD_GOOD_MIN = 4;
    /** MOOD_LINK: days needed in each group, each with something asked. */
    static final int MOOD_MIN_DAYS = 3;
    /** MOOD_LINK: percentage points between the routine on low days and on good days. */
    static final int MOOD_MIN_POINTS = 20;

    private SecondBrainPatterns() {}

    /**
     * The patterns of the eight weeks beginning on {@code firstWeekStart}, at most {@link #MAX}.
     *
     * <p>An item gets one pattern: the first that matches in the order WEEKDAY_MISS, FALLING,
     * OFTEN_SKIPPED, RISING, LONG_STEADY, so a habit is never both "falling" and "skipped a
     * lot" on the same page. The list is ordered by {@link SecondBrainPatternKind}'s
     * declaration order, and inside a kind the strongest comes first.
     *
     * @param window snapshots of those eight weeks only, oldest first. Empty with ROUTINES off
     * @param moods  mood levels by day. Empty with MOOD off, and then there is no MOOD_LINK
     * @param live   the habits and tasks that exist now
     */
    static List<SecondBrainPatternDTO> find(List<RoutineSnapshot> window, LocalDate firstWeekStart,
                                            Map<LocalDate, Integer> moods, Live live) {
        if (window.isEmpty()) {
            return List.of();
        }
        LocalDate laterHalfStart = firstWeekStart.plusWeeks(SecondBrainWeek.CLOSED_WEEKS / 2);
        LocalDate lastWeekStart = firstWeekStart.plusWeeks(SecondBrainWeek.CLOSED_WEEKS - 1L);

        List<Found> found = new ArrayList<>();
        for (Item item : items(window)) {
            Found pattern = forItem(item, firstWeekStart, laterHalfStart, lastWeekStart, live);
            if (pattern != null) {
                found.add(pattern);
            }
        }
        found.addAll(areas(window, laterHalfStart, live));
        Found mood = moodLink(window, moods);
        if (mood != null) {
            found.add(mood);
        }

        return found.stream()
                .sorted(Comparator.comparing((Found one) -> one.pattern().kind())
                        .thenComparing(Comparator.comparingInt(Found::strength).reversed())
                        .thenComparing(one -> one.pattern().name() == null ? "" : one.pattern().name()))
                .limit(MAX)
                .map(Found::pattern)
                .toList();
    }

    /** @param strength bigger is stronger; only compared inside one kind */
    private record Found(SecondBrainPatternDTO pattern, int strength) {}

    // ---- one item ----

    private record Time(LocalDate day, boolean checked, boolean skipped) {}

    private static final class Item {
        final SnapshotItemType type;
        final UUID itemId;
        String name;
        final List<Time> times = new ArrayList<>();

        Item(SnapshotItemType type, UUID itemId) {
            this.type = type;
            this.itemId = itemId;
        }
    }

    /**
     * Every item of the window with each time it came up, keyed the way the briefing keys an
     * item across days. The name kept is the latest one in the snapshots.
     */
    private static List<Item> items(List<RoutineSnapshot> window) {
        Map<String, Item> byKey = new LinkedHashMap<>();
        for (RoutineSnapshot snapshot : window) {
            for (SnapshotCheck check : snapshot.getChecks()) {
                Item item = byKey.computeIfAbsent(DailyBriefingFactsBuilder.itemKey(check),
                        key -> new Item(check.getItemType(), check.getOriginalItemId()));
                item.name = check.getItemName();
                item.times.add(new Time(snapshot.getSnapshotDate(), check.isChecked(), check.isSkipped()));
            }
        }
        return List.copyOf(byKey.values());
    }

    private static Tally tally(List<Time> times) {
        int checked = 0;
        int skipped = 0;
        for (Time time : times) {
            // Same precedence as SecondBrainWeek.Tally: a skipped time is out of both sides.
            if (time.skipped()) {
                skipped++;
            } else if (time.checked()) {
                checked++;
            }
        }
        return new Tally(times.size(), checked, skipped);
    }

    private static Found forItem(Item item, LocalDate firstWeekStart, LocalDate laterHalfStart,
                                 LocalDate lastWeekStart, Live live) {
        Tally earlier = tally(item.times.stream().filter(time -> time.day().isBefore(laterHalfStart)).toList());
        Tally later = tally(item.times.stream().filter(time -> !time.day().isBefore(laterHalfStart)).toList());
        boolean comparable = earlier.answered() >= TREND_MIN_TIMES_PER_HALF
                && later.answered() >= TREND_MIN_TIMES_PER_HALF;
        int moved = comparable ? later.percent() - earlier.percent() : 0;

        Found weekday = weekdayMiss(item, live);
        if (weekday != null) {
            return weekday;
        }
        if (moved <= -TREND_MIN_POINTS) {
            return new Found(pattern(SecondBrainPatternKind.FALLING, item, live, null, null, null, null,
                    earlier.percent(), later.percent(), null), -moved);
        }
        if (later.asked() >= SKIPPED_MIN_TIMES && later.skipped() * 100 >= SKIPPED_MIN_PERCENT * later.asked()) {
            return new Found(pattern(SecondBrainPatternKind.OFTEN_SKIPPED, item, live, null, later.asked(), null,
                    later.skipped(), null, null, null), later.skipped() * 100_000 / later.asked() + later.skipped());
        }
        if (moved >= TREND_MIN_POINTS) {
            return new Found(pattern(SecondBrainPatternKind.RISING, item, live, null, null, null, null,
                    earlier.percent(), later.percent(), null), moved);
        }
        return longSteady(item, firstWeekStart, lastWeekStart, live);
    }

    /**
     * Not done on one weekday at least {@link #WEEKDAY_MIN_MISSED} times and on at least
     * {@link #WEEKDAY_MIN_MISSED_PERCENT} percent of that weekday's times, while the other
     * weekdays, with at least {@link #WEEKDAY_MIN_OTHER_TIMES} times between them, go at most
     * half as badly. Not done means skipped or left open: a habit skipped every Monday is
     * missed on Mondays. When two weekdays qualify, the worse one is reported.
     */
    private static Found weekdayMiss(Item item, Live live) {
        int[] asked = new int[8];
        int[] missed = new int[8];
        int allAsked = 0;
        int allMissed = 0;
        for (Time time : item.times) {
            int weekday = time.day().getDayOfWeek().getValue();
            asked[weekday]++;
            allAsked++;
            if (!time.checked()) {
                missed[weekday]++;
                allMissed++;
            }
        }
        Found worst = null;
        for (int weekday = 1; weekday <= 7; weekday++) {
            int onDay = asked[weekday];
            int missedOnDay = missed[weekday];
            int otherDays = allAsked - onDay;
            int missedOtherDays = allMissed - missedOnDay;
            boolean matches = onDay >= WEEKDAY_MIN_TIMES
                    && missedOnDay >= WEEKDAY_MIN_MISSED
                    && missedOnDay * 100 >= WEEKDAY_MIN_MISSED_PERCENT * onDay
                    && otherDays >= WEEKDAY_MIN_OTHER_TIMES
                    // missedOtherDays / otherDays <= (missedOnDay / onDay) / divisor, in whole numbers.
                    && missedOtherDays * onDay * WEEKDAY_OTHER_RATE_DIVISOR <= missedOnDay * otherDays;
            if (!matches) {
                continue;
            }
            int strength = missedOnDay * 100_000 / onDay + missedOnDay;
            if (worst == null || strength > worst.strength()) {
                worst = new Found(pattern(SecondBrainPatternKind.WEEKDAY_MISS, item, live, weekday, onDay,
                        missedOnDay, null, null, null, null), strength);
            }
        }
        return worst;
    }

    /**
     * Done every time it came up, with no skip, for at least {@link #STEADY_MIN_WEEKS} closed
     * weeks in a row ending with the last closed one, over at least {@link #STEADY_MIN_TIMES}
     * times. A week in which it never came up ends the run: "four weeks in a row" has to mean
     * four weeks it was asked for.
     */
    private static Found longSteady(Item item, LocalDate firstWeekStart, LocalDate lastWeekStart, Live live) {
        int weeks = 0;
        int times = 0;
        for (LocalDate week = lastWeekStart; !week.isBefore(firstWeekStart); week = week.minusWeeks(1)) {
            LocalDate start = week;
            LocalDate end = SecondBrainWeek.endOf(week);
            Tally inWeek = tally(item.times.stream()
                    .filter(time -> !time.day().isBefore(start) && !time.day().isAfter(end)).toList());
            if (inWeek.asked() == 0 || inWeek.checked() != inWeek.asked()) {
                break;
            }
            weeks++;
            times += inWeek.asked();
        }
        if (weeks < STEADY_MIN_WEEKS || times < STEADY_MIN_TIMES) {
            return null;
        }
        return new Found(pattern(SecondBrainPatternKind.LONG_STEADY, item, live, null, null, null, null,
                null, null, weeks), weeks * 1_000 + times);
    }

    private static SecondBrainPatternDTO pattern(SecondBrainPatternKind kind, Item item, Live live,
            Integer weekday, Integer asked, Integer missed, Integer skipped,
            Integer fromPercent, Integer toPercent, Integer weeks) {
        // The live name while the thing exists, the snapshot's last name once it is gone.
        LiveItem now = live.of(item.type, item.itemId);
        return new SecondBrainPatternDTO(kind,
                item.type == SnapshotItemType.HABIT
                        ? SecondBrainPatternSubjectType.HABIT : SecondBrainPatternSubjectType.TASK,
                now == null ? null : item.itemId,
                now == null ? item.name : now.name(),
                weekday, asked, missed, skipped, fromPercent, toPercent, weeks);
    }

    // ---- categories ----

    /**
     * A category whose share of items done moved by at least {@link #AREA_MIN_POINTS} between
     * the halves, with at least {@link #AREA_MIN_TIMES_PER_HALF} times in each. Counted by
     * {@link SecondBrainWeek#areaCounts}, like the areas block.
     */
    private static List<Found> areas(List<RoutineSnapshot> window, LocalDate laterHalfStart, Live live) {
        LocalDate first = window.get(0).getSnapshotDate();
        LocalDate last = window.get(window.size() - 1).getSnapshotDate();
        Map<UUID, AreaCount> earlier = SecondBrainWeek.areaCounts(
                SecondBrainWeek.between(window, first, laterHalfStart.minusDays(1)), live);
        Map<UUID, AreaCount> later = SecondBrainWeek.areaCounts(
                SecondBrainWeek.between(window, laterHalfStart, last), live);

        List<Found> found = new ArrayList<>();
        later.forEach((categoryId, after) -> {
            AreaCount before = earlier.get(categoryId);
            if (before == null || before.asked() < AREA_MIN_TIMES_PER_HALF
                    || after.asked() < AREA_MIN_TIMES_PER_HALF) {
                return;
            }
            int moved = after.percent() - before.percent();
            if (Math.abs(moved) < AREA_MIN_POINTS) {
                return;
            }
            found.add(new Found(new SecondBrainPatternDTO(
                    moved < 0 ? SecondBrainPatternKind.AREA_FALLING : SecondBrainPatternKind.AREA_RISING,
                    SecondBrainPatternSubjectType.CATEGORY, categoryId, after.category().getName(),
                    null, null, null, null, before.percent(), after.percent(), null), Math.abs(moved)));
        });
        return found;
    }

    // ---- mood ----

    /**
     * Whether the routine goes differently on low-mood days than on good ones: at least
     * {@link #MOOD_MIN_DAYS} days of each, every one with something asked and not skipped, and
     * the two groups at least {@link #MOOD_MIN_POINTS} points apart. It says the two move
     * together and nothing about which causes which. Levels only: the journal is never read.
     */
    private static Found moodLink(List<RoutineSnapshot> window, Map<LocalDate, Integer> moods) {
        if (moods.isEmpty()) {
            return null;
        }
        Tally low = Tally.NONE;
        Tally good = Tally.NONE;
        int lowDays = 0;
        int goodDays = 0;
        for (Map.Entry<LocalDate, Tally> day : SecondBrainWeek.tallyByDay(window).entrySet()) {
            Integer level = moods.get(day.getKey());
            if (level == null || day.getValue().answered() == 0) {
                continue;
            }
            if (level <= MOOD_LOW_MAX) {
                low = low.plus(day.getValue());
                lowDays++;
            } else if (level >= MOOD_GOOD_MIN) {
                good = good.plus(day.getValue());
                goodDays++;
            }
        }
        if (lowDays < MOOD_MIN_DAYS || goodDays < MOOD_MIN_DAYS) {
            return null;
        }
        int apart = Math.abs(good.percent() - low.percent());
        if (apart < MOOD_MIN_POINTS) {
            return null;
        }
        return new Found(new SecondBrainPatternDTO(SecondBrainPatternKind.MOOD_LINK, null, null, null,
                null, null, null, null, low.percent(), good.percent(), null), apart);
    }
}
