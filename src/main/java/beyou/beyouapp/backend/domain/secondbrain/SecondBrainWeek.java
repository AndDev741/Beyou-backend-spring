package beyou.beyouapp.backend.domain.secondbrain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import beyou.beyouapp.backend.domain.briefing.DailyBriefingFactsBuilder;
import beyou.beyouapp.backend.domain.category.Category;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotCheck;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;

/**
 * The week arithmetic and the counting that the weekly review, the patterns and the drift list
 * share. One place, so "a week", "a percent" and "a category's share" mean the same thing in
 * all three and on the areas block that was there before them.
 *
 * <p>A week is Monday to Sunday on the account's own calendar. The caller resolves "today"
 * (see {@code SecondBrainStore.today}); nothing here reads a clock.
 *
 * <p>Everything works on snapshots already in memory. The page reads its whole window once
 * ({@link SecondBrainSignals}) and slices it with {@link #between}, which is what keeps the
 * page at one snapshot query however many blocks are computed from it.
 */
final class SecondBrainWeek {

    /** How many closed weeks the page looks back over: the line of weeks and the patterns. */
    static final int CLOSED_WEEKS = 8;

    private SecondBrainWeek() {}

    /** The Monday of the last week that is over on {@code today}. */
    static LocalDate lastClosedStart(LocalDate today) {
        return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
    }

    /** The Monday the eight closed weeks begin on. */
    static LocalDate windowStart(LocalDate today) {
        return lastClosedStart(today).minusWeeks(CLOSED_WEEKS - 1L);
    }

    /** The Sunday of the week that begins on {@code weekStart}. */
    static LocalDate endOf(LocalDate weekStart) {
        return weekStart.plusDays(6);
    }

    /** The snapshots dated {@code from} to {@code to}, both included, in the order given. */
    static List<RoutineSnapshot> between(List<RoutineSnapshot> snapshots, LocalDate from, LocalDate to) {
        return snapshots.stream()
                .filter(snapshot -> !snapshot.getSnapshotDate().isBefore(from)
                        && !snapshot.getSnapshotDate().isAfter(to))
                .toList();
    }

    /**
     * Times routine items came up, and what became of them.
     *
     * @param asked   every time, skipped ones included
     * @param checked times checked
     * @param skipped times skipped
     */
    record Tally(int asked, int checked, int skipped) {

        static final Tally NONE = new Tally(0, 0, 0);

        /** Times asked without the skips: what a percentage is out of. */
        int answered() {
            return asked - skipped;
        }

        /** Checked over answered. Null when nothing was asked or everything was skipped. */
        Integer percent() {
            return DailyBriefingFactsBuilder.percent(checked, answered());
        }

        /**
         * A skipped time is out of both sides of the percentage, the way
         * {@code DailyBriefingFactsBuilder} counts a week, so this page's percent for seven
         * days is the briefing's percent for the same seven days.
         */
        Tally plus(SnapshotCheck check) {
            if (check.isSkipped()) {
                return new Tally(asked + 1, checked, skipped + 1);
            }
            return new Tally(asked + 1, checked + (check.isChecked() ? 1 : 0), skipped);
        }

        Tally plus(Tally other) {
            return new Tally(asked + other.asked, checked + other.checked, skipped + other.skipped);
        }
    }

    static Tally tally(List<RoutineSnapshot> snapshots) {
        Tally total = Tally.NONE;
        for (RoutineSnapshot snapshot : snapshots) {
            for (SnapshotCheck check : snapshot.getChecks()) {
                total = total.plus(check);
            }
        }
        return total;
    }

    /** One tally per day that has a snapshot. A day with none is absent, which is not a zero. */
    static Map<LocalDate, Tally> tallyByDay(List<RoutineSnapshot> snapshots) {
        Map<LocalDate, Tally> byDay = new LinkedHashMap<>();
        for (RoutineSnapshot snapshot : snapshots) {
            Tally day = byDay.getOrDefault(snapshot.getSnapshotDate(), Tally.NONE);
            for (SnapshotCheck check : snapshot.getChecks()) {
                day = day.plus(check);
            }
            byDay.put(snapshot.getSnapshotDate(), day);
        }
        return byDay;
    }

    /**
     * A habit or task that exists now, as far as these blocks need it.
     *
     * @param name       what the person calls it today
     * @param categories its categories, as loaded with it
     */
    record LiveItem(String name, List<Category> categories) {}

    /**
     * The habits and tasks the account has now, by id. A snapshot check remembers the item it
     * was made from, and this is how a block finds out whether that item is still there, what
     * it is called now, and which categories it counts under.
     */
    record Live(Map<UUID, LiveItem> habits, Map<UUID, LiveItem> tasks) {

        static final Live NONE = new Live(Map.of(), Map.of());

        /** The item a check was made from, or null when the snapshot kept no id or it is gone. */
        LiveItem of(SnapshotItemType type, UUID itemId) {
            if (itemId == null) {
                return null;
            }
            return (type == SnapshotItemType.HABIT ? habits : tasks).get(itemId);
        }
    }

    /**
     * One category's routine items over some days.
     *
     * @param asked   times its items came up and were not skipped
     * @param checked how many of those were checked
     */
    record AreaCount(Category category, int asked, int checked) {

        Integer percent() {
            return DailyBriefingFactsBuilder.percent(checked, asked);
        }
    }

    /**
     * Routine items by category, in the order each category first came up.
     *
     * <p>Each check that came up and was not skipped counts once for every category of its
     * item, so an item in two categories counts in both. A check whose habit or task has since
     * been deleted has no categories left to count under and is left out. Skips are out of both
     * sides: a skip is an answer, not a miss.
     *
     * <p>The one way a category is counted. The areas block, the review's areas and the area
     * patterns all come through here, so they cannot disagree about the same days.
     */
    static Map<UUID, AreaCount> areaCounts(List<RoutineSnapshot> snapshots, Live live) {
        Map<UUID, AreaCount> counts = new LinkedHashMap<>();
        for (RoutineSnapshot snapshot : snapshots) {
            for (SnapshotCheck check : snapshot.getChecks()) {
                if (check.isSkipped()) {
                    continue;
                }
                LiveItem item = live.of(check.getItemType(), check.getOriginalItemId());
                if (item == null || item.categories() == null) {
                    continue;
                }
                // Distinct by id: a join can hand the same category back twice.
                Map<UUID, Category> distinct = new LinkedHashMap<>();
                item.categories().forEach(category -> distinct.putIfAbsent(category.getId(), category));
                for (Category category : distinct.values()) {
                    AreaCount before = counts.get(category.getId());
                    counts.put(category.getId(), new AreaCount(category,
                            (before == null ? 0 : before.asked()) + 1,
                            (before == null ? 0 : before.checked()) + (check.isChecked() ? 1 : 0)));
                }
            }
        }
        return counts;
    }
}
