package beyou.beyouapp.backend.domain.secondbrain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import beyou.beyouapp.backend.domain.category.Category;
import beyou.beyouapp.backend.domain.routine.snapshot.RoutineSnapshot;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotCheck;
import beyou.beyouapp.backend.domain.routine.snapshot.SnapshotItemType;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.Live;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeek.LiveItem;

/**
 * Routine history built in memory for the pattern and drift rules, which are pure functions of
 * snapshots. One snapshot per day, each time an item came up one check, so a test reads as what
 * happened: "Gym came up on these days and was done on those".
 */
final class SnapshotWindow {

    /** What became of one time an item came up. */
    enum Was { DONE, LEFT, SKIPPED }

    /** A habit or task of the account, with the id the snapshots remember it by. */
    record Thing(SnapshotItemType type, UUID id, String name) {

        static Thing habit(String name) {
            return new Thing(SnapshotItemType.HABIT, UUID.randomUUID(), name);
        }

        static Thing task(String name) {
            return new Thing(SnapshotItemType.TASK, UUID.randomUUID(), name);
        }
    }

    private final Map<LocalDate, RoutineSnapshot> byDay = new TreeMap<>();
    private final Map<UUID, LiveItem> habits = new HashMap<>();
    private final Map<UUID, LiveItem> tasks = new HashMap<>();

    /** Registers the thing as still existing, under these categories. Without this it reads as deleted. */
    SnapshotWindow alive(Thing thing, Category... categories) {
        return alive(thing, thing.name(), categories);
    }

    /** Still existing, and called something else now than the snapshots remember. */
    SnapshotWindow alive(Thing thing, String nameNow, Category... categories) {
        (thing.type() == SnapshotItemType.HABIT ? habits : tasks)
                .put(thing.id(), new LiveItem(nameNow, List.of(categories)));
        return this;
    }

    /** The thing came up once on {@code day}. */
    SnapshotWindow on(LocalDate day, Thing thing, Was was) {
        RoutineSnapshot snapshot = byDay.computeIfAbsent(day, date -> {
            RoutineSnapshot created = new RoutineSnapshot();
            created.setSnapshotDate(date);
            created.setChecks(new ArrayList<>());
            return created;
        });
        SnapshotCheck check = new SnapshotCheck();
        check.setSnapshot(snapshot);
        check.setItemType(thing.type());
        check.setOriginalItemId(thing.id());
        check.setItemName(thing.name());
        check.setChecked(was == Was.DONE);
        check.setSkipped(was == Was.SKIPPED);
        snapshot.getChecks().add(check);
        return this;
    }

    /**
     * The thing came up once a day from {@code first}, for as many days as there are outcomes:
     * {@code done} of them done, then {@code left} left open, then {@code skipped} skipped.
     */
    SnapshotWindow run(LocalDate first, Thing thing, int done, int left, int skipped) {
        LocalDate day = first;
        for (int i = 0; i < done + left + skipped; i++) {
            on(day, thing, i < done ? Was.DONE : i < done + left ? Was.LEFT : Was.SKIPPED);
            day = day.plusDays(1);
        }
        return this;
    }

    /** The snapshots, oldest first. */
    List<RoutineSnapshot> snapshots() {
        return List.copyOf(byDay.values());
    }

    Live live() {
        return new Live(habits, tasks);
    }

    static Category category(String name) {
        Category category = new Category();
        category.setId(UUID.randomUUID());
        category.setName(name);
        category.setIconId("icon");
        return category;
    }
}
