package beyou.beyouapp.backend.mcp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.aiAgent.BefreeTools;
import beyou.beyouapp.backend.domain.aiAgent.ConnectionTools;
import beyou.beyouapp.backend.domain.aiAgent.MeteredToolCallback;
import beyou.beyouapp.backend.domain.aiAgent.NotionTools;
import beyou.beyouapp.backend.domain.aiAgent.Tools;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The in-app assistant's tools, as an outside agent is offered them.
 *
 * <p>They are the same beans, so a tool added to the assistant tomorrow is on {@code /mcp} the same
 * day. What is written here is only what the assistant never needed to say about them: which ones
 * read, which ones can lose something, and which ones reach another app. An agent asks its person
 * before a call on the strength of that, and a connection allowed to look only is offered the
 * first kind alone. {@code McpToolCatalogTest} fails when a tool is in none of the sets, or in two.
 * Until somebody sorts it, such a tool counts as one that can lose something.
 */
@Component
public class McpToolCatalog {

    /** Which app a tool belongs to. Everything but Beyou itself needs the person's separate yes. */
    enum App {
        BEYOU, GOOGLE, BEFREE, NOTION
    }

    record Entry(String name, String title, String description, JsonNode inputSchema, boolean readOnly,
            boolean destructive, App app, ToolCallback callback) {
    }

    /**
     * Tools of the assistant an outside agent is not given, because they only mean something inside
     * the assistant's own chat: one overwrites the notes of the conversation, the other draws in it.
     */
    static final Set<String> CHAT_ONLY = Set.of("updateChatContext", "showDiagram");

    /** They change nothing, in Beyou or outside. */
    static final Set<String> READS = Set.of(McpContextTool.NAME,
            "getUserHabits", "getUserCategories", "getUserTasks", "getUserGoals", "readItemNotes",
            "readSecondBrainWeek", "getUserRoutines", "getTodayRoutine", "getUserSchedules", "getFocusDay",
            "getUserConfiguration", "getUserMoodHistory", "getCalendar", "getQuickNotes", "listStudyTopics",
            "getStudyBoard", "getStudyPlanForToday", "getStudyToday", "listStudyCycles", "getStudyCycle",
            "listStudySessions",
            "getGoogleCalendar", "searchGmail", "readGmailMessage", "getPendingApprovals",
            "listBefreeTools", "callBefreeRead", "listNotionTools", "callNotionRead");

    /** They add something, flip something that flips back, or put a proposal in the approval queue. */
    static final Set<String> ADDS = Set.of(
            "createUserHabit", "createUserCategory", "createUserTask", "createUserGoal", "createUserRoutine",
            "createUserListRoutine", "createUserSchedule", "createCalendarTask", "createQuickNote",
            "createStudyCycle", "rememberAboutUser", "rememberAboutItem", "addTaskToRoutineSection",
            "addHabitToRoutineSection", "addMicroTask", "addStudyNode", "addStudyNotes", "addStudyDiagram",
            "connectStudyNodes", "generateStudyCards", "logStudySession", "submitUserFeedback",
            // Reads, and writes the pinned micro-tasks onto the entry while it does.
            "getItemMicroTasks",
            "completeUserGoal", "increaseUserGoalValue", "decreaseUserGoalValue", "archiveUserGoal",
            "moveUserGoalUnder", "checkRoutineItem", "skipRoutineItem", "toggleMicroTask", "pinMicroTask",
            "reorderMicroTasks", "completeCalendarTask", "setStudyNodeStatus",
            "queueGoogleCalendarEvent", "queueEmail", "queueBefreeAction", "queueNotionAction");

    /** They delete, or replace what was there with what they are sent. */
    static final Set<String> CHANGES = Set.of(
            "editUserHabit", "deleteUserHabit", "editUserCategory", "deleteUserCategory", "editUserTask",
            "deleteUserTask", "editUserGoal", "deleteUserGoal", "editUserRoutine", "editUserListRoutine",
            "setRoutineItemDays", "removeRoutineItem", "deleteUserRoutine", "updateUserSchedule",
            "deleteUserSchedule", "deleteMicroTask", "updateUserConfiguration", "logUserMood", "editCalendarTask",
            "deleteCalendarTask", "editStudyNode", "disconnectStudyNodes", "removeStudyNode", "reorderStudyBoard",
            "editStudyCycle", "editStudyBlock", "archiveStudyCycle", "deleteStudyCycle", "deleteStudySession");

    private final List<Entry> entries;

    public McpToolCatalog(McpContextTool context, Tools tools, ConnectionTools connectionTools, BefreeTools befreeTools,
            NotionTools notionTools, MeterRegistry meterRegistry, ObjectMapper mapper) {
        List<Entry> all = new ArrayList<>();
        add(all, App.BEYOU, context, meterRegistry, mapper);
        add(all, App.BEYOU, tools, meterRegistry, mapper);
        add(all, App.GOOGLE, connectionTools, meterRegistry, mapper);
        add(all, App.BEFREE, befreeTools, meterRegistry, mapper);
        add(all, App.NOTION, notionTools, meterRegistry, mapper);
        // Reflection hands methods back in no fixed order, and a list that shuffles between
        // restarts costs the agent its prompt cache. The context tool leads: it is called first.
        all.sort(Comparator.comparing((Entry entry) -> !entry.name().equals(McpContextTool.NAME))
                .thenComparing(Entry::name));
        this.entries = List.copyOf(all);
    }

    List<Entry> entries() {
        return entries;
    }

    private static void add(List<Entry> all, App app, Object bean, MeterRegistry meterRegistry, ObjectMapper mapper) {
        for (ToolCallback callback : ToolCallbacks.from(bean)) {
            var definition = callback.getToolDefinition();
            String name = definition.name();
            if (CHAT_ONLY.contains(name)) {
                continue;
            }
            boolean reads = READS.contains(name);
            all.add(new Entry(name, title(name), definition.description(), mapper.readTree(definition.inputSchema()),
                    reads, !reads && !ADDS.contains(name), app, new MeteredToolCallback(callback, meterRegistry)));
        }
    }

    /** createUserHabit becomes "Create user habit": what an agent shows its person before a call. */
    static String title(String name) {
        String words = name.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase();
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }
}
