package beyou.beyouapp.backend.domain.aiAgent;

import java.util.List;
import java.util.Map;

/**
 * Which frontend domains a WRITE tool touches — travels inside the
 * toolFinished event so the client refetches exactly what changed.
 * Read tools return empty (readSecondBrainWeek and readItemNotes among them),
 * and so does updateChatContext.
 * Domain names match the frontend Redux slices, with the exceptions noted
 * on their entries: a page that holds its own state and reads again when
 * told to.
 */
public final class AgentToolDomains {

    private static final Map<String, List<String>> WRITE_TOOLS = Map.ofEntries(
            // Habits
            Map.entry("createUserHabit", List.of("habits")),
            Map.entry("editUserHabit", List.of("habits")),
            Map.entry("deleteUserHabit", List.of("habits")),
            // Categories (habit cards embed category data, so refresh both)
            Map.entry("createUserCategory", List.of("categories")),
            Map.entry("editUserCategory", List.of("categories", "habits")),
            Map.entry("deleteUserCategory", List.of("categories")),
            // Tasks
            Map.entry("createUserTask", List.of("tasks")),
            Map.entry("editUserTask", List.of("tasks")),
            Map.entry("deleteUserTask", List.of("tasks")),
            // Goals (complete awards XP -> perfil; increase/decrease don't)
            Map.entry("createUserGoal", List.of("goals")),
            Map.entry("editUserGoal", List.of("goals")),
            Map.entry("deleteUserGoal", List.of("goals")),
            Map.entry("moveUserGoalUnder", List.of("goals")),
            Map.entry("archiveUserGoal", List.of("goals")),
            Map.entry("completeUserGoal", List.of("goals", "perfil")),
            Map.entry("increaseUserGoalValue", List.of("goals")),
            Map.entry("decreaseUserGoalValue", List.of("goals")),
            // Routines
            Map.entry("createUserRoutine", List.of("routines")),
            Map.entry("editUserRoutine", List.of("routines")),
            Map.entry("createUserListRoutine", List.of("routines")),
            Map.entry("editUserListRoutine", List.of("routines")),
            Map.entry("deleteUserRoutine", List.of("routines")),
            Map.entry("addTaskToRoutineSection", List.of("routines")),
            Map.entry("addHabitToRoutineSection", List.of("routines")),
            Map.entry("removeRoutineItem", List.of("routines")),
            // Check-in (check awards XP -> perfil; skip only marks the item)
            Map.entry("checkRoutineItem", List.of("routines", "perfil")),
            Map.entry("skipRoutineItem", List.of("routines")),
            // Schedules live inside routines on the client — no separate slice.
            Map.entry("createUserSchedule", List.of("routines")),
            Map.entry("updateUserSchedule", List.of("routines")),
            Map.entry("deleteUserSchedule", List.of("routines")),
            // Configuration
            Map.entry("updateUserConfiguration", List.of("perfil")),
            // Focus Mode micro-tasks. getItemMicroTasks is in here despite reading like a get:
            // it materialises the user's pinned names onto the entry, so it can create rows, and
            // a client that did not refetch would be showing a list the server no longer has.
            Map.entry("getItemMicroTasks", List.of("focus")),
            Map.entry("addMicroTask", List.of("focus")),
            Map.entry("toggleMicroTask", List.of("focus")),
            Map.entry("pinMicroTask", List.of("focus")),
            Map.entry("deleteMicroTask", List.of("focus")),
            Map.entry("reorderMicroTasks", List.of("focus")),
            // Mood. getUserMoodHistory only reads, so it stays out of this map.
            Map.entry("logUserMood", List.of("mood")),
            // Calendar. getCalendar only reads. There is no calendar slice: the page and the widget
            // hold their own range, and the client turns this domain into "re-read it" (and, on web,
            // a reminder resync, so a task the chat set for ten minutes from now still reminds).
            // Completing pays XP, so perfil rides along.
            Map.entry("createCalendarTask", List.of("calendar")),
            Map.entry("editCalendarTask", List.of("calendar")),
            Map.entry("deleteCalendarTask", List.of("calendar")),
            Map.entry("completeCalendarTask", List.of("calendar", "perfil")),
            // Quick notes (the Ideas board). getQuickNotes only reads.
            Map.entry("createQuickNote", List.of("quickNotes")),
            // Memory. There is no secondBrain slice: the Second Brain page holds its own state,
            // and a page left open while the assistant saved a line showed the old profile until
            // it was reloaded. The clients turn this domain into "read the page again, quietly".
            Map.entry("rememberAboutUser", List.of("secondBrain")),
            Map.entry("rememberAboutItem", List.of("secondBrain")),
            // Study notebook. listStudyTopics, getStudyPlanForToday and getStudyBoard only read.
            // perfil rides along wherever a page's status can move: finishing a page pays XP, and
            // adding or removing a node can finish or reopen the page that holds the board.
            Map.entry("addStudyNode", List.of("notebook", "perfil")),
            Map.entry("editStudyNode", List.of("notebook")),
            Map.entry("setStudyNodeStatus", List.of("notebook", "perfil")),
            Map.entry("connectStudyNodes", List.of("notebook")),
            Map.entry("disconnectStudyNodes", List.of("notebook")),
            Map.entry("removeStudyNode", List.of("notebook", "perfil")),
            Map.entry("reorderStudyBoard", List.of("notebook")),
            Map.entry("addStudyNotes", List.of("notebook")),
            // showDiagram only draws in the chat and stays out of this map, like the other reads.
            Map.entry("addStudyDiagram", List.of("notebook")),
            Map.entry("generateStudyCards", List.of("notebook")),
            // Study cycles. getStudyToday, listStudyCycles, getStudyCycle and listStudySessions only
            // read (getStudyToday fixes the concept of each topic's first open block, which changes
            // nothing a client shows).
            Map.entry("createStudyCycle", List.of("studyCycles")),
            Map.entry("editStudyCycle", List.of("studyCycles")),
            Map.entry("editStudyBlock", List.of("studyCycles")),
            Map.entry("archiveStudyCycle", List.of("studyCycles")),
            Map.entry("deleteStudyCycle", List.of("studyCycles")),
            Map.entry("logStudySession", List.of("studyCycles")),
            Map.entry("deleteStudySession", List.of("studyCycles")),
            // Outside apps. getGoogleCalendar, searchGmail, readGmailMessage and
            // getPendingApprovals only read. The two queue tools write nothing outside Beyou:
            // they add a proposal, and the clients turn this domain into "read the approval
            // queue and the assistant's home again".
            Map.entry("queueGoogleCalendarEvent", List.of("approvals")),
            Map.entry("queueEmail", List.of("approvals")),
            // beFree. listBefreeTools and callBefreeRead only read; a proposed change is one
            // more card in the same queue.
            Map.entry("queueBefreeAction", List.of("approvals")),
            // Notion, the same: listNotionTools and callNotionRead only read.
            Map.entry("queueNotionAction", List.of("approvals")));

    private AgentToolDomains() {}

    public static List<String> domainsOf(String toolName) {
        return WRITE_TOOLS.getOrDefault(toolName, List.of());
    }
}
