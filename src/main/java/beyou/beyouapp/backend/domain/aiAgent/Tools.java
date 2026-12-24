package beyou.beyouapp.backend.domain.aiAgent;

import beyou.beyouapp.backend.domain.routine.RoutineType;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.aiAgent.chat.ChatService;
import beyou.beyouapp.backend.domain.calendar.CalendarService;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarDayDTO;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarOverviewDTO;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarRoutineDTO;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarRoutineSource;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarTaskCompletionDTO;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarTaskRequestDTO;
import beyou.beyouapp.backend.domain.calendar.dto.CalendarTaskResponseDTO;
import beyou.beyouapp.backend.domain.category.CategoryService;
import beyou.beyouapp.backend.domain.category.dto.CategoryEditRequestDTO;
import beyou.beyouapp.backend.domain.category.dto.CategoryRequestDTO;
import beyou.beyouapp.backend.domain.category.dto.CategoryResponseDTO;
import beyou.beyouapp.backend.domain.common.DTO.RefreshUiDTO;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.feedback.FeedbackCategory;
import beyou.beyouapp.backend.domain.feedback.FeedbackService;
import beyou.beyouapp.backend.domain.feedback.dto.CreateFeedbackRequestDTO;
import beyou.beyouapp.backend.domain.feedback.dto.FeedbackContextDTO;
import beyou.beyouapp.backend.domain.focus.FocusService;
import beyou.beyouapp.backend.domain.focus.dto.CreateMicroTaskRequestDTO;
import beyou.beyouapp.backend.domain.focus.dto.FocusDayResponseDTO;
import beyou.beyouapp.backend.domain.focus.dto.FocusMicroTaskResponseDTO;
import beyou.beyouapp.backend.domain.focus.dto.ReorderMicroTasksRequestDTO;
import beyou.beyouapp.backend.domain.goal.GoalService;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.domain.goal.dto.CreateGoalRequestDTO;
import beyou.beyouapp.backend.domain.goal.dto.EditGoalRequestDTO;
import beyou.beyouapp.backend.domain.goal.dto.GoalResponseDTO;
import beyou.beyouapp.backend.domain.habit.HabitService;
import beyou.beyouapp.backend.domain.habit.dto.CreateHabitDTO;
import beyou.beyouapp.backend.domain.habit.dto.EditHabitDTO;
import beyou.beyouapp.backend.domain.habit.dto.HabitResponseDTO;
import beyou.beyouapp.backend.domain.notebook.NotebookPageService;
import beyou.beyouapp.backend.domain.aiAgent.notebook.StudyBoardEditor;
import beyou.beyouapp.backend.domain.aiAgent.notebook.StudyCycleAssistant;
import beyou.beyouapp.backend.domain.aiAgent.notebook.StudyDiagramEditor;
import beyou.beyouapp.backend.domain.notebook.diagram.DiagramSpec;
import beyou.beyouapp.backend.domain.notebook.dto.HomeResponseDTO;
import beyou.beyouapp.backend.domain.mood.MoodService;
import beyou.beyouapp.backend.domain.mood.dto.SetMoodLevelDTO;
import beyou.beyouapp.backend.domain.quicknote.QuickNoteColor;
import beyou.beyouapp.backend.domain.quicknote.QuickNoteService;
import beyou.beyouapp.backend.domain.quicknote.dto.QuickNoteCreateRequestDTO;
import beyou.beyouapp.backend.domain.quicknote.dto.QuickNoteResponseDTO;
import beyou.beyouapp.backend.domain.routine.schedule.ScheduleService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainFactKind;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainFactOrigin;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainNoteOrigin;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainNotes;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainStore;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSubject;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSubjectType;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainNoteDTO;
import beyou.beyouapp.backend.domain.routine.schedule.dto.CreateScheduleDTO;
import beyou.beyouapp.backend.domain.routine.schedule.dto.ScheduleResponseDTO;
import beyou.beyouapp.backend.domain.routine.schedule.dto.UpdateScheduleDTO;
import beyou.beyouapp.backend.domain.routine.schedule.WeekDay;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.DiaryRoutineService;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.DiaryRoutineRequestDTO;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.RoutineItemRequestDTO;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.RoutineSectionRequestDTO;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.DiaryRoutineResponseDTO;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.itemGroup.CheckGroupRequestDTO;
import beyou.beyouapp.backend.domain.routine.specializedRoutines.dto.itemGroup.SkipGroupRequestDTO;
import beyou.beyouapp.backend.domain.task.TaskService;
import beyou.beyouapp.backend.domain.task.dto.CreateTaskRequestDTO;
import beyou.beyouapp.backend.domain.task.dto.EditTaskRequestDTO;
import beyou.beyouapp.backend.domain.task.dto.TaskResponseDTO;
import beyou.beyouapp.backend.notification.preferences.NotificationPreferencesService;
import beyou.beyouapp.backend.notification.preferences.ReminderSettings;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserService;
import beyou.beyouapp.backend.user.dto.UserEditDTO;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;

@Component
@Slf4j
public class Tools {

    private static final int MAX_ITEMS_PER_TYPE = 100;

    @Autowired
    private HabitService habitService;
    @Autowired
    private CategoryService categoryService;
    @Autowired
    private TaskService taskService;
    @Autowired
    private GoalService goalService;
    @Autowired
    private ChatService chatService;
    @Autowired
    private DiaryRoutineService diaryRoutineService;
    @Autowired
    private ScheduleService scheduleService;
    @Autowired
    private UserService userService;
    @Autowired
    private FeedbackService feedbackService;
    @Autowired
    private FocusService focusService;
    @Autowired
    private MoodService moodService;
    @Autowired
    private QuickNoteService quickNoteService;
    @Autowired
    private CalendarService calendarService;
    @Autowired
    private NotificationPreferencesService notificationPreferencesService;
    @Autowired
    private NotebookPageService notebookPageService;
    @Autowired
    private StudyBoardEditor studyBoardEditor;
    @Autowired
    private StudyCycleAssistant studyCycleAssistant;
    @Autowired
    private StudyDiagramEditor studyDiagramEditor;
    @Autowired
    private SecondBrainStore secondBrainStore;
    @Autowired
    private SecondBrainNotes secondBrainNotes;
    @Autowired
    private SecondBrainService secondBrainService;
    @Autowired
    private Validator validator;

    private UUID userId(ToolContext toolContext) {
        return (UUID) toolContext.getContext().get("userId");
    }

    private UUID chatId(ToolContext toolContext) {
        return (UUID) toolContext.getContext().get("chatId");
    }

    private String currentPage(ToolContext toolContext) {
        return (String) toolContext.getContext().get("currentPage");
    }

    /**
     * The routine entry the person has open in Focus Mode, or null when they are not in it.
     *
     * <p>Never used to fill in an omitted argument. It is here so that a tool refusing a missing
     * itemGroupId can name the one the person is actually looking at, which is the difference
     * between the model asking a useful question and the model guessing.
     */
    private UUID selectedFocusItem(ToolContext toolContext) {
        return (UUID) toolContext.getContext().get("selectedItemGroupId");
    }

    /**
     * The whole User, for the services that take one.
     *
     * <p>Everything else in here passes a userId, but FocusService needs the entity: the day a
     * micro-task or a cycle is filed under comes from the owner's own timezone via
     * {@link UserDateResolver}, not from the server's clock.
     */
    private User loadUser(ToolContext toolContext) {
        return userService.findUserById(userId(toolContext));
    }

    /**
     * The REST controllers enforce Bean Validation via @Valid, but tool calls
     * reach the services directly — the LLM can omit or mangle fields the UI
     * makes mandatory (e.g. a habit with importance but no dificulty). Same
     * constraints, enforced here; the message lists every violated field so
     * the model can fix its next attempt.
     */
    private <T> T valid(T dto) {
        // A model that sends the fields without the declared wrapper object binds the
        // whole DTO as null; the validator's own HV000116 for that says nothing usable.
        if (dto == null) {
            throw new IllegalArgumentException(
                    "Missing tool arguments: send a JSON object with the fields this tool's schema declares");
        }
        Set<ConstraintViolation<T>> violations = validator.validate(dto);
        if (!violations.isEmpty()) {
            String details = violations.stream()
                    .map(violation -> violation.getPropertyPath() + " " + violation.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new IllegalArgumentException("Invalid " + dto.getClass().getSimpleName() + ": " + details);
        }
        return dto;
    }

    /** Lenient on the leading zero, one optional seconds block. */
    private static final DateTimeFormatter TOOL_TIME = DateTimeFormatter.ofPattern("H:mm[:ss]");

    /**
     * Times reach this class as raw model output, and a bare LocalTime.parse escapes
     * the valid() contract: "7:00" (no leading zero) threw DateTimeParseException and
     * a missing value threw NPE, neither telling the model what to send. The near-miss
     * is accepted; garbage comes back as a message the model can act on.
     */
    private LocalTime parseTime(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + field + ": send a time as HH:mm, e.g. 07:30");
        }
        try {
            return LocalTime.parse(value.trim(), TOOL_TIME);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid " + field + " \"" + value
                    + "\": send a time as HH:mm between 00:00 and 23:59, e.g. 07:30");
        }
    }

    /**
     * Same contract as {@link #parseTime}, for a day. Null and blank come back as null rather than
     * as a refusal: the tools that take a date all mean "today" when it is left out, and today is
     * the user's own day, which only the caller can resolve.
     */
    private LocalDate parseDate(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid " + field + " \"" + value
                    + "\": send a date as YYYY-MM-DD, e.g. 2026-08-30");
        }
    }

    /**
     * The routine entry a micro-task hangs off, refused rather than guessed when it is missing.
     *
     * <p>Writing to the wrong entry is silent: the row lands on a list the person is not looking
     * at, and they find it later without a way to explain it. So a missing id is an error, and the
     * message says where the real one lives — naming the entry open in Focus Mode when there is
     * one, which is the id the model most likely meant.
     */
    private UUID requireItemGroup(UUID itemGroupId, ToolContext toolContext) {
        if (itemGroupId != null) {
            return itemGroupId;
        }
        UUID selected = selectedFocusItem(toolContext);
        throw new IllegalArgumentException("Missing itemGroupId: it is a routine ENTRY id "
                + "(habitGroupId or taskGroupId from getUserRoutines), never a habit or task id"
                + (selected == null
                        ? ""
                        : ". The user has entry " + selected + " open in Focus Mode right now"));
    }

    // Habits
    @Tool(description = "Get all user habits (Max items 100)")
    List<HabitResponseDTO> getUserHabits(ToolContext toolContext) {
        log.info("AI agent is using habits tool for user: {}", userId(toolContext));
        return habitService.getHabits(userId(toolContext)).stream()
                .limit(MAX_ITEMS_PER_TYPE)
                .toList();
    }

    @Tool(description = "Create a new user habit")
    ResponseEntity<Map<String, String>> createUserHabit(CreateHabitDTO habit, ToolContext toolContext) {
        log.info("AI agent is creating a habit for user: {}", userId(toolContext));
        return habitService.createHabit(valid(habit), userId(toolContext));
    }

    @Tool(description = "Edit an existing user habit. All fields are required, send the current values for fields that should not change")
    Map<String, String> editUserHabit(EditHabitDTO habit, ToolContext toolContext) {
        log.info("AI agent is editing habit {} for user: {}", habit.habitId(), userId(toolContext));
        return habitService.editHabit(valid(habit), userId(toolContext)).getBody();
    }

    @Tool(description = "Delete a user habit by its id. Fails if the habit is used in a routine")
    Map<String, String> deleteUserHabit(UUID habitId, ToolContext toolContext) {
        log.info("AI agent is deleting habit {} for user: {}", habitId, userId(toolContext));
        return habitService.deleteHabit(habitId, userId(toolContext)).getBody();
    }

    // Categories
    @Tool(description = "Get all user categories (Max items 100)")
    List<CategoryResponseDTO> getUserCategories(ToolContext toolContext) {
        log.info("AI agent is using categories tool for user: {}", userId(toolContext));
        return categoryService.getAllCategories(userId(toolContext)).stream()
                .limit(MAX_ITEMS_PER_TYPE)
                .toList();
    }

    @Tool(description = "Create a new user category")
    Map<String, Object> createUserCategory(CategoryRequestDTO category, ToolContext toolContext) {
        log.info("AI agent is creating a category for user: {}", userId(toolContext));
        return categoryService.createCategory(valid(category), userId(toolContext)).getBody();
    }

    @Tool(description = "Edit an existing user category. All fields are required, send the current values for fields that should not change")
    Map<String, Object> editUserCategory(CategoryEditRequestDTO category, ToolContext toolContext) {
        log.info("AI agent is editing category {} for user: {}", category.categoryId(), userId(toolContext));
        return categoryService.editCategory(valid(category), userId(toolContext)).getBody();
    }

    @Tool(description = "Delete a user category by its id. Fails if the category is used in a habit")
    Map<String, String> deleteUserCategory(String categoryId, ToolContext toolContext) {
        log.info("AI agent is deleting category {} for user: {}", categoryId, userId(toolContext));
        return categoryService.deleteCategory(categoryId, userId(toolContext)).getBody();
    }

    // Tasks
    @Tool(description = "Get all user tasks (Max items 100)")
    List<TaskResponseDTO> getUserTasks(ToolContext toolContext) {
        log.info("AI agent is using tasks tool for user: {}", userId(toolContext));
        return taskService.getAllTasks(userId(toolContext)).stream()
                .limit(MAX_ITEMS_PER_TYPE)
                .toList();
    }

    @Tool(description = "Create a new user task: an item that routines hold and repeat. For a one-off thing on "
            + "a date (a bill on Friday, an appointment, \"remind me to...\") use createCalendarTask instead")
    Map<String, String> createUserTask(CreateTaskRequestDTO task, ToolContext toolContext) {
        log.info("AI agent is creating a task for user: {}", userId(toolContext));
        return taskService.createTask(valid(task), userId(toolContext)).getBody();
    }

    @Tool(description = "Edit an existing user task. All fields are required, send the current values for fields that should not change")
    Map<String, String> editUserTask(EditTaskRequestDTO task, ToolContext toolContext) {
        log.info("AI agent is editing task {} for user: {}", task.taskId(), userId(toolContext));
        return taskService.editTask(valid(task), userId(toolContext)).getBody();
    }

    @Tool(description = "Delete a user task by its id. Fails if the task is used in a routine")
    Map<String, String> deleteUserTask(UUID taskId, ToolContext toolContext) {
        log.info("AI agent is deleting task {} for user: {}", taskId, userId(toolContext));
        return taskService.deleteTask(taskId, userId(toolContext)).getBody();
    }

    // Goals
    @Tool(description = "Get all user goals (Max items 100). A goal with archivedAt set has been archived by the user: "
            + "put away, not deleted. Leave archived goals out of plans, progress summaries and suggestions unless the user asks about them")
    List<GoalResponseDTO> getUserGoals(ToolContext toolContext) {
        log.info("AI agent is using goals tool for user: {}", userId(toolContext));
        // Active goals first, so the cap never trades one the user is working on for one they
        // put away. The sort is stable, so each group keeps the order it came in.
        return goalService.getAllGoals(userId(toolContext)).stream()
                .sorted(java.util.Comparator.comparing((GoalResponseDTO g) -> g.archivedAt() != null))
                .limit(MAX_ITEMS_PER_TYPE)
                .toList();
    }

    @Tool(description = "Create a new user goal. A goal cannot be created already completed: a COMPLETED status starts as IN_PROGRESS. "
            + "Goals can be nested up to 3 levels (big goal > medium > small): set parentId to the id of an existing goal from getUserGoals to create it as a sub-goal, or leave it null for a top-level goal")
    Map<String, String> createUserGoal(CreateGoalRequestDTO goal, ToolContext toolContext) {
        log.info("AI agent is creating a goal for user: {}", userId(toolContext));
        return goalService.createGoal(valid(goal), userId(toolContext)).getBody();
    }

    @Tool(description = "Edit an existing user goal. All fields are required, send the current values for fields that should not change (including parentId, or the goal is detached to the top level). Completion is not editable here: 'complete' is ignored and a COMPLETED status is refused — use the goal completion tool, which is what moves the XP. To only change the parent, prefer moveUserGoalUnder")
    Map<String, String> editUserGoal(EditGoalRequestDTO goal, ToolContext toolContext) {
        log.info("AI agent is editing goal {} for user: {}", goal.goalId(), userId(toolContext));
        return goalService.editGoal(valid(goal), userId(toolContext)).getBody();
    }

    @Tool(description = "Make a goal a sub-goal of another goal (by id or by name for both), or move it to the top level by sending no parent. "
            + "The parent must be the user's own goal, must not be a sub-goal of the goal being moved, and the chain can be at most 3 levels deep")
    GoalResponseDTO moveUserGoalUnder(
            @ToolParam(description = "The goal to move: its id from getUserGoals, or its name as the user said it") String goal,
            @ToolParam(description = "The new parent goal: id or name. Optional; omit to make the goal top-level", required = false) String parent,
            ToolContext toolContext) {
        UUID userId = userId(toolContext);
        UUID goalId = resolveGoalId(goal, userId);
        UUID parentId = (parent == null || parent.isBlank()) ? null : resolveGoalId(parent, userId);
        log.info("AI agent is moving goal {} under {} for user: {}", goalId, parentId, userId);
        return goalService.moveUnder(goalId, parentId, userId);
    }

    @Tool(description = "Delete a user goal, by id or by name")
    Map<String, String> deleteUserGoal(@ToolParam(description = "The goal: its id from getUserGoals, or the goal name as the user said it") String goal, ToolContext toolContext) {
        UUID userId = userId(toolContext);
        UUID goalId = resolveGoalId(goal, userId);
        log.info("AI agent is deleting goal {} for user: {}", goalId, userId);
        return goalService.deleteGoal(goalId, userId).getBody();
    }

    @Tool(description = "Archive a goal (put it away without deleting it) or restore an archived one, by id or by name. "
            + "Its sub-goals are archived with it, and restoring brings back the ones archived together. "
            + "Archiving moves no XP and does not change the goal's status; an archived goal cannot take new sub-goals")
    List<GoalResponseDTO> archiveUserGoal(
            @ToolParam(description = "The goal: its id from getUserGoals, or the goal name as the user said it") String goal,
            @ToolParam(description = "true to archive, false to restore. Optional; defaults to true", required = false) Boolean archived,
            ToolContext toolContext) {
        UUID userId = userId(toolContext);
        UUID goalId = resolveGoalId(goal, userId);
        boolean archive = archived == null || archived;
        log.info("AI agent is {} goal {} for user: {}", archive ? "archiving" : "restoring", goalId, userId);
        return goalService.setArchived(goalId, archive, userId);
    }

    @Tool(description = "Toggle a goal completion, by id or by name. Completing awards XP, un-completing removes it")
    RefreshUiDTO completeUserGoal(@ToolParam(description = "The goal: its id from getUserGoals, or the goal name as the user said it") String goal, ToolContext toolContext) {
        UUID userId = userId(toolContext);
        UUID goalId = resolveGoalId(goal, userId);
        log.info("AI agent is toggling completion of goal {} for user: {}", goalId, userId);
        return goalService.checkGoal(goalId, userId);
    }

    @Tool(description = "Increase a goal's current value by a given amount (defaults to 1 if not specified). Identify the goal by id or by name")
    GoalResponseDTO increaseUserGoalValue(
            @ToolParam(description = "The goal: its id from getUserGoals, or the goal name as the user said it") String goal,
            @ToolParam(description = "Amount to increase by, optional (defaults to 1)") Double value,
            ToolContext toolContext) {
        UUID userId = userId(toolContext);
        UUID goalId = resolveGoalId(goal, userId);
        log.info("AI agent is increasing goal {} for user: {}", goalId, userId);
        return goalService.increaseCurrentValue(goalId, value, userId);
    }

    @Tool(description = "Decrease a goal's current value by a given amount (defaults to 1 if not specified, never below 0). Identify the goal by id or by name")
    GoalResponseDTO decreaseUserGoalValue(
            @ToolParam(description = "The goal: its id from getUserGoals, or the goal name as the user said it") String goal,
            @ToolParam(description = "Amount to decrease by, optional (defaults to 1)") Double value,
            ToolContext toolContext) {
        UUID userId = userId(toolContext);
        UUID goalId = resolveGoalId(goal, userId);
        log.info("AI agent is decreasing goal {} for user: {}", goalId, userId);
        return goalService.decreaseCurrentValue(goalId, value, userId);
    }


    /**
     * Turn whatever the model sent for a goal into an id that exists.
     *
     * <p>The agent used to take a raw {@code UUID} here, and it fabricated them: on the
     * turn that produced this change it sent two ids in a row that were in nobody's
     * database, the second one *after* having called {@code getUserGoals} and been handed
     * the real ones. The prompt already forbids inventing ids, so the fix is not another
     * rule — it is removing the field that can be invented. A name is something the user
     * actually said, and resolving it is the server's job.
     *
     * <p>An id is still accepted, because that is what {@code getUserGoals} returns and
     * there is no reason to make the correct path harder. Names match exactly first, then
     * as a unique substring: two goals containing "read" is ambiguous, and guessing between
     * them is how you update the wrong one.
     */
    private UUID resolveGoalId(String sent, UUID userId) {
        List<GoalResponseDTO> goals = goalService.getAllGoals(userId);
        String trimmed = sent == null ? "" : sent.trim();
        if (!trimmed.isBlank()) {
            for (GoalResponseDTO goal : goals) {
                if (goal.id().toString().equalsIgnoreCase(trimmed)) {
                    return goal.id();
                }
            }
            UUID exact = uniqueMatch(goals, name -> name.equalsIgnoreCase(trimmed));
            if (exact != null) {
                return exact;
            }
            String lowered = trimmed.toLowerCase();
            UUID partial = uniqueMatch(goals, name -> name.toLowerCase().contains(lowered));
            if (partial != null) {
                return partial;
            }
        }
        throw new BusinessException(ErrorKey.GOAL_NOT_FOUND, goalNotResolvedMessage(trimmed, goals));
    }

    private static UUID uniqueMatch(List<GoalResponseDTO> goals, java.util.function.Predicate<String> test) {
        List<GoalResponseDTO> hits = goals.stream()
                .filter(goal -> goal.name() != null && test.test(goal.name()))
                .toList();
        return hits.size() == 1 ? hits.get(0).id() : null;
    }

    /**
     * The error the agent reads when resolution fails. It lists the user's real goals so
     * the next attempt can be right, following {@code ItemGroupService}: a message that
     * only says "not found" leaves the model to either give up or retry the same wrong
     * value, and on the reported turn it did something worse — it offered to delete the
     * goal and recreate it, which is how the user ended up with a duplicate.
     *
     * <p>Users never see this text; the frontend renders GOAL_NOT_FOUND from its own
     * translations.
     */
    private static String goalNotResolvedMessage(String sent, List<GoalResponseDTO> goals) {
        if (goals.isEmpty()) {
            return "This user has no goals at all, so '" + sent + "' cannot be resolved. "
                    + "Ask before creating one.";
        }
        String available = goals.stream()
                .map(goal -> goal.name() + " -> " + goal.id())
                .collect(Collectors.joining("; "));
        return "No goal matches '" + sent + "'. Do not invent an id or create a replacement. "
                + "The user's goals are: " + available;
    }

    // Memory: what Beyou keeps about the person, shown on their Second Brain page. These replaced
    // updateGlobalContext, a hidden note the model rewrote for itself; every line here is one
    // the person can read, correct and delete.
    @Tool(description = "Save one lasting fact about the user to their Second Brain profile, the lines every "
            + "conversation reads: something they work toward (OBJECTIVE), something they enjoy (LIKE), or their "
            + "circumstances (ABOUT). One short line in their words and language, 200 characters at most, that will "
            + "still be true next month. Never a secret or sensitive data. Fails when the profile already holds 20 "
            + "lines: tell the user to delete one on the Second Brain page (/second-brain)")
    Map<String, Object> rememberAboutUser(
            @ToolParam(description = "OBJECTIVE, LIKE or ABOUT") String kind,
            @ToolParam(description = "The line, in the user's words and language, 200 characters at most") String text,
            ToolContext toolContext) {
        UUID userId = userId(toolContext);
        log.info("AI agent is saving a profile line for user: {}", userId);
        SecondBrainFactDTO fact = secondBrainStore.rememberFact(userId, parseFactKind(kind),
                requireText(text), SecondBrainFactOrigin.ASSISTANT);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", "Saved to the profile on the Second Brain page");
        result.put("kind", fact.kind());
        result.put("line", fact.text());
        return result;
    }

    @Tool(description = "Save a dated note about one of the user's habits, goals, routines or categories: why they "
            + "started it, what usually gets in the way, what changed. A change is a new note; the old ones stay as "
            + "the thing's timeline on the Second Brain page. Read the id with getUserHabits, getUserGoals, "
            + "getUserRoutines or getUserCategories first; never invent one. One short sentence in the user's words, "
            + "500 characters at most. Never a secret or sensitive data")
    Map<String, Object> rememberAboutItem(
            @ToolParam(description = "HABIT, GOAL, ROUTINE or CATEGORY") String itemType,
            @ToolParam(description = "The item's id, from the get tool of its type") String itemId,
            @ToolParam(description = "The note, in the user's words and language, 500 characters at most") String text,
            ToolContext toolContext) {
        UUID userId = userId(toolContext);
        SecondBrainSubjectType type = parseItemType(itemType);
        UUID id = parseUuidOrNull(itemId == null ? "" : itemId.trim());
        String note = requireText(text);
        log.info("AI agent is saving a note on {} {} for user: {}", type, id, userId);
        // Ownership first: someone else's id, a deleted thing and a made-up id all read the same.
        SecondBrainSubject thing = (id == null ? java.util.Optional.<SecondBrainSubject>empty()
                : secondBrainNotes.live(userId, type, id))
                .orElseThrow(() -> new IllegalArgumentException("No " + type.name().toLowerCase(Locale.ROOT)
                        + " with id '" + itemId + "' belongs to this user. Read the real id with "
                        + getToolFor(type) + " and do not invent one"));
        java.util.Optional<SecondBrainNoteDTO> saved =
                secondBrainNotes.add(userId, type, thing.id(), note, SecondBrainNoteOrigin.ASSISTANT);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", saved.isPresent()
                ? "Noted on the Second Brain page" : "Already noted: the same words were there");
        result.put("item", thing.name());
        result.put("note", saved.map(SecondBrainNoteDTO::text).orElse(note));
        return result;
    }

    @Tool(description = "Read what the user told Beyou about one of their things: the dated notes of every habit, "
            + "goal, routine or category whose name contains the text you send, including things they deleted. "
            + "Call it when the conversation turns to a thing listed under \"Things with notes\". Read only")
    List<Map<String, Object>> readItemNotes(
            @ToolParam(description = "The thing's name, or part of it, as the user said it") String name,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading memory notes for user: {}", user.getId());
        ZoneId zone = UserDateResolver.zoneOf(user);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Missing name: send the thing's name, or part of it, as the user said it");
        }
        return secondBrainNotes.readByName(user.getId(), name.strip()).stream()
                .map(subject -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("type", subject.formerType() != null ? subject.formerType() : subject.type());
                    row.put("name", subject.name());
                    if (subject.formerType() != null || subject.type() == SecondBrainSubjectType.LOOSE) {
                        row.put("deleted", true);
                    }
                    row.put("notes", subject.notes().stream().map(note -> {
                        Map<String, Object> line = new LinkedHashMap<>();
                        line.put("date", note.createdAt().atZone(zone).toLocalDate().toString());
                        line.put("text", note.text());
                        line.put("origin", note.origin());
                        return line;
                    }).toList());
                    return row;
                })
                .toList();
    }

    @Tool(description = "Read how the user's weeks have been going, from their Second Brain page: the last closed "
            + "week in numbers (routine, goals, life areas) with the review written about it and what they said "
            + "they want from the week, the patterns of the last eight weeks (a habit missed on one weekday, one "
            + "fading or coming back), and what they are drifting from right now. Call it when they ask how their "
            + "week went, what they keep missing, or why something is slipping. Read only, no arguments")
    Map<String, Object> readSecondBrainWeek(ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading the Second Brain week for user: {}", user.getId());
        return secondBrainService.weekForAssistant(user);
    }

    private static SecondBrainFactKind parseFactKind(String value) {
        String name = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        for (SecondBrainFactKind kind : SecondBrainFactKind.values()) {
            if (name.equals(kind.name()) || name.equals(kind.name() + "S")) {
                return kind;
            }
        }
        throw new IllegalArgumentException("Invalid kind \"" + value + "\": use OBJECTIVE, LIKE or ABOUT");
    }

    private static SecondBrainSubjectType parseItemType(String value) {
        String name = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return switch (name) {
            case "HABIT" -> SecondBrainSubjectType.HABIT;
            case "GOAL" -> SecondBrainSubjectType.GOAL;
            case "ROUTINE" -> SecondBrainSubjectType.ROUTINE;
            case "CATEGORY" -> SecondBrainSubjectType.CATEGORY;
            default -> throw new IllegalArgumentException("Invalid itemType \"" + value
                    + "\": use HABIT, GOAL, ROUTINE or CATEGORY");
        };
    }

    private static String getToolFor(SecondBrainSubjectType type) {
        return switch (type) {
            case HABIT -> "getUserHabits";
            case GOAL -> "getUserGoals";
            case ROUTINE -> "getUserRoutines";
            default -> "getUserCategories";
        };
    }

    private static String requireText(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Missing text: send the words to keep");
        }
        return text.strip();
    }

    @Tool(description = "Remember facts about THIS conversation only (task at hand, decisions made). "
            + "OVERWRITES the previous chat context — always send the full compact summary, max 1000 "
            + "characters. Never store secrets or sensitive data")
    Map<String, String> updateChatContext(String context, ToolContext toolContext) {
        log.info("AI agent is updating chat context for chat {} of user: {}",
                chatId(toolContext), userId(toolContext));
        chatService.updateChatContext(context, chatId(toolContext), userId(toolContext));
        return Map.of("success", "Chat context updated");
    }

    // Routines
    @Tool(description = "Get all user routines with their sections, habit groups and task groups "
            + "(includes the group ids needed for check/skip and the schedule if any)")
    List<DiaryRoutineResponseDTO> getUserRoutines(ToolContext toolContext) {
        log.info("AI agent is using routines tool for user: {}", userId(toolContext));
        return diaryRoutineService.getAllDiaryRoutines(userId(toolContext)).stream()
                .limit(MAX_ITEMS_PER_TYPE)
                .toList();
    }

    @Tool(description = "Get the routine scheduled for today, or null if none is scheduled")
    DiaryRoutineResponseDTO getTodayRoutine(ToolContext toolContext) {
        log.info("AI agent is using today-routine tool for user: {}", userId(toolContext));
        User user = loadUser(toolContext);
        return diaryRoutineService.getTodayRoutineScheduled(user.getId(), UserDateResolver.today(user));
    }

    @Tool(description = "Create a new DAILY routine: sections with HH:mm windows. For a plain "
            + "checklist with no times use createUserListRoutine instead. Sections need name, "
            + "iconId and HH:mm start/end times; "
            + "habitGroup/taskGroup items reference existing habitId/taskId and their times must be "
            + "inside the section time window. Send NO id anywhere in this payload — not for the "
            + "routine, the sections or the items; the server assigns them and ignores any id you "
            + "send here. If the routine needs a habit or task the user does "
            + "not have yet, create it first with createUserHabit/createUserTask — never point an "
            + "item at an unrelated habit just because it exists. An item that belongs only on some "
            + "of the routine's days (\"clean the fish tank only on Saturday\") carries days, e.g. "
            + "[\"Saturday\"]; leave days out for an item that runs every day the routine does")
    DiaryRoutineResponseDTO createUserRoutine(DiaryRoutineRequestDTO routine, ToolContext toolContext) {
        log.info("AI agent is creating a routine for user: {}", userId(toolContext));
        return diaryRoutineService.createDiaryRoutine(valid(withIcons(routine)), userId(toolContext));
    }

    @Tool(description = "FULL RESTRUCTURE of a routine: the structure REPLACES the current one — any "
            + "section or item you omit is DELETED. Send the complete routine fetched first via "
            + "getUserRoutines. For adding or removing a single item prefer addTaskToRoutineSection / "
            + "addHabitToRoutineSection / removeRoutineItem")
    DiaryRoutineResponseDTO editUserRoutine(UUID routineId, DiaryRoutineRequestDTO routine, ToolContext toolContext) {
        log.info("AI agent is editing routine {} for user: {}", routineId, userId(toolContext));
        return diaryRoutineService.updateDiaryRoutine(routineId, valid(withIcons(routine)), userId(toolContext));
    }

    @Tool(description = "Create a LIST routine: a flat checklist with NO sections and NO times, "
            + "which the user ticks off whenever they like during the day. Send only name, iconId "
            + "and items; each item names EXACTLY ONE of habitId or taskId, never both and never "
            + "neither, and the order you send them is the order the user sees. Send NO id on any "
            + "item — the server assigns them. Do NOT send routineSections; a list has none. If the "
            + "user does not have the habit or task yet, create it first with "
            + "createUserHabit/createUserTask. A list routine still has to be scheduled with "
            + "createSchedule before it shows on the dashboard, exactly like a daily one")
    DiaryRoutineResponseDTO createUserListRoutine(String name, String iconId,
            List<RoutineItemRequestDTO> items, ToolContext toolContext) {
        log.info("AI agent is creating a list routine for user: {}", userId(toolContext));
        DiaryRoutineRequestDTO routine = new DiaryRoutineRequestDTO(
                name, AiIconCatalog.orDefault(iconId), RoutineType.LIST, null, items);
        return diaryRoutineService.createDiaryRoutine(valid(routine), userId(toolContext));
    }

    @Tool(description = "FULL REPLACE of a LIST routine's items: the list you send REPLACES the "
            + "current one, and any item you omit is DELETED along with its check history. Fetch the "
            + "routine first with getUserRoutines and echo back the id of every item you are keeping, "
            + "otherwise the user loses the record of every day they ticked it. Each item names "
            + "EXACTLY ONE of habitId or taskId. Order is the order you send")
    DiaryRoutineResponseDTO editUserListRoutine(UUID routineId, String name, String iconId,
            List<RoutineItemRequestDTO> items, ToolContext toolContext) {
        log.info("AI agent is editing list routine {} for user: {}", routineId, userId(toolContext));
        DiaryRoutineRequestDTO routine = new DiaryRoutineRequestDTO(
                name, AiIconCatalog.orDefault(iconId), RoutineType.LIST, null, items);
        return diaryRoutineService.updateDiaryRoutine(routineId, valid(routine), userId(toolContext));
    }

    /**
     * Every routine and section leaves here with an icon.
     *
     * The model is asked for one and usually gives one, but it drops the field often
     * enough that icon-less sections reached real routines, and a section with no
     * icon reads as a hole in a list where everything else has one. Every other
     * creation path already defaults it (the onboarding wizard runs the same
     * catalog), so this is the agent catching up rather than a new rule. An id the
     * catalog does not know degrades to the default too.
     */
    private DiaryRoutineRequestDTO withIcons(DiaryRoutineRequestDTO routine) {
        if (routine == null) {
            return null;
        }
        List<RoutineSectionRequestDTO> sections = routine.routineSections() == null ? null
                : routine.routineSections().stream()
                        .map(section -> new RoutineSectionRequestDTO(
                                section.id(), section.name(), AiIconCatalog.orDefault(section.iconId()),
                                section.startTime(), section.endTime(),
                                section.taskGroup(), section.habitGroup(), section.favorite()))
                        .toList();
        // routine.type(), NOT a hardcoded DAILY: this helper is on the path of every routine
        // the agent creates or edits, and forcing the type here would silently turn a list
        // back into a daily routine with no sections, which validation then rejects with a
        // message about sections the model never sent.
        return new DiaryRoutineRequestDTO(routine.name(), AiIconCatalog.orDefault(routine.iconId()),
                routine.type(), sections, routine.items());
    }

    @Tool(description = "Add ONE existing task to a routine section. Times are HH:mm inside the "
            + "section window. routineId/sectionId come from getUserRoutines, taskId from getUserTasks")
    DiaryRoutineResponseDTO addTaskToRoutineSection(UUID routineId, UUID sectionId, UUID taskId,
            String startTime, String endTime,
            @ToolParam(description = ITEM_DAYS_PARAM, required = false) List<WeekDay> days,
            ToolContext toolContext) {
        log.info("AI agent is adding task {} to routine {} for user: {}", taskId, routineId, userId(toolContext));
        return diaryRoutineService.addTaskToSection(routineId, sectionId, taskId,
                parseTime(startTime, "startTime"), parseTime(endTime, "endTime"), daySet(days),
                userId(toolContext));
    }

    @Tool(description = "Add ONE existing habit to a routine section. Times are HH:mm inside the "
            + "section window. routineId/sectionId come from getUserRoutines, habitId from getUserHabits. "
            + "If the user has no habit for what they asked for, create it with createUserHabit first "
            + "rather than adding a habit that only looks close")
    DiaryRoutineResponseDTO addHabitToRoutineSection(UUID routineId, UUID sectionId, UUID habitId,
            String startTime, String endTime,
            @ToolParam(description = ITEM_DAYS_PARAM, required = false) List<WeekDay> days,
            ToolContext toolContext) {
        log.info("AI agent is adding habit {} to routine {} for user: {}", habitId, routineId, userId(toolContext));
        return diaryRoutineService.addHabitToSection(routineId, sectionId, habitId,
                parseTime(startTime, "startTime"), parseTime(endTime, "endTime"), daySet(days),
                userId(toolContext));
    }

    @Tool(description = "Limit ONE routine item to some week days, by its GROUP id (habitGroup/taskGroup "
            + "id, or a list item's id, from getUserRoutines). The item then shows only on those days, "
            + "and only when the routine itself is scheduled on them: \"clean the fish tank only on "
            + "Saturday\" in a Saturday-and-Sunday routine is days [\"Saturday\"]. Send an empty list "
            + "to make the item run every day the routine does again. Works for daily and list routines")
    DiaryRoutineResponseDTO setRoutineItemDays(UUID routineId, UUID groupId,
            @ToolParam(description = "Week days, Monday..Sunday (any letter case; Portuguese day names "
                    + "work too). Empty list = every day the routine runs") List<WeekDay> days,
            ToolContext toolContext) {
        log.info("AI agent is setting the days of group {} in routine {} for user: {}",
                groupId, routineId, userId(toolContext));
        Set<WeekDay> wanted = daySet(days);
        return diaryRoutineService.setItemDays(routineId, groupId,
                wanted == null ? Set.of() : wanted, userId(toolContext));
    }

    /** The optional per-item days a tool received, as the set the service takes. */
    private static Set<WeekDay> daySet(List<WeekDay> days) {
        if (days == null) {
            return null;
        }
        Set<WeekDay> set = new HashSet<>();
        days.stream().filter(Objects::nonNull).forEach(set::add);
        return set;
    }

    private static final String ITEM_DAYS_PARAM = "Optional. Week days this item runs on, inside the "
            + "routine's own days (Monday..Sunday, any letter case; Portuguese day names work too). Omit "
            + "it for an item that runs every day the routine does";

    @Tool(description = "Remove ONE item from a routine by its GROUP id (habitGroup/taskGroup id from "
            + "the routine structure, NOT the habit/task id). The habit/task itself is kept. Confirm "
            + "with the user before removing")
    DiaryRoutineResponseDTO removeRoutineItem(UUID routineId, UUID groupId, ToolContext toolContext) {
        log.info("AI agent is removing group {} from routine {} for user: {}", groupId, routineId, userId(toolContext));
        return diaryRoutineService.removeItemFromRoutine(routineId, groupId, userId(toolContext));
    }

    @Tool(description = "Delete a user routine by its id (also removes its snapshots and schedule)")
    Map<String, String> deleteUserRoutine(UUID routineId, ToolContext toolContext) {
        log.info("AI agent is deleting routine {} for user: {}", routineId, userId(toolContext));
        diaryRoutineService.deleteDiaryRoutine(routineId, userId(toolContext));
        return Map.of("success", "Routine deleted successfully");
    }

    // Schedules
    @Tool(description = "Get all routine schedules (which routine runs on which week days)")
    List<ScheduleResponseDTO> getUserSchedules(ToolContext toolContext) {
        log.info("AI agent is using schedules tool for user: {}", userId(toolContext));
        return scheduleService.findAll(userId(toolContext));
    }

    @Tool(description = "Schedule a routine on week days (Monday..Sunday, any letter case; Portuguese "
            + "day names work too). A day can only have one routine — scheduling over an already-taken "
            + "day moves that day to this routine")
    ScheduleResponseDTO createUserSchedule(CreateScheduleDTO schedule, ToolContext toolContext) {
        log.info("AI agent is creating a schedule for user: {}", userId(toolContext));
        return ScheduleResponseDTO.from(scheduleService.create(valid(schedule), userId(toolContext)));
    }

    @Tool(description = "Update a schedule's week days by scheduleId")
    ScheduleResponseDTO updateUserSchedule(UpdateScheduleDTO schedule, ToolContext toolContext) {
        log.info("AI agent is updating schedule {} for user: {}", schedule.scheduleId(), userId(toolContext));
        return ScheduleResponseDTO.from(scheduleService.update(valid(schedule), userId(toolContext)));
    }

    @Tool(description = "Delete a schedule by its id (the routine stays, just unscheduled)")
    Map<String, String> deleteUserSchedule(UUID scheduleId, ToolContext toolContext) {
        log.info("AI agent is deleting schedule {} for user: {}", scheduleId, userId(toolContext));
        scheduleService.delete(scheduleId, userId(toolContext));
        return Map.of("success", "Schedule deleted successfully");
    }

    // Routine check-in
    @Tool(description = "Toggle done/not-done for ONE routine item on a date. Send routineId, the date "
            + "(YYYY-MM-DD, usually today) and EITHER habitGroupDTO {habitGroupId, startTime} OR "
            + "taskGroupDTO {taskGroupId, startTime} — group ids come from the routine structure, NOT "
            + "habit/task ids. Checking awards XP: only call on explicit user request")
    RefreshUiDTO checkRoutineItem(CheckGroupRequestDTO checkRequest, ToolContext toolContext) {
        log.info("AI agent is checking a routine item on routine {} for user: {}",
                checkRequest.routineId(), userId(toolContext));
        return diaryRoutineService.checkAndUncheckGroup(valid(checkRequest), userId(toolContext));
    }

    @Tool(description = "Skip or unskip ONE routine item on a date (skipped items don't hurt the "
            + "streak). Same shape as checkRoutineItem plus skip=true|false")
    RefreshUiDTO skipRoutineItem(SkipGroupRequestDTO skipRequest, ToolContext toolContext) {
        log.info("AI agent is skipping a routine item on routine {} for user: {}",
                skipRequest.routineId(), userId(toolContext));
        return diaryRoutineService.skipOrUnskipGroup(valid(skipRequest), userId(toolContext));
    }

    // Focus Mode
    //
    // Micro-tasks hang off a routine ENTRY (habitGroup/taskGroup), the same id check and skip
    // take, and they are always "today" — the server files them under the owner's own day, so no
    // tool here accepts a date for a write.
    //
    // Cycles are deliberately read-only. A cycle is the record that somebody actually sat through
    // a timer, and the client only reports one that ran out; a tool that writes them would let the
    // agent invent history the person never lived. Same reasoning as the XP rule on check-in.

    @Tool(description = "Get the micro-tasks on ONE routine entry for today. itemGroupId is the "
            + "entry id (habitGroupId or taskGroupId from getUserRoutines), NOT a habit or task id. "
            + "Note this read also materialises the user's pinned micro-tasks onto that entry, so "
            + "it can create rows: call it because the user asked about the list, not to peek")
    List<FocusMicroTaskResponseDTO> getItemMicroTasks(
            @ToolParam(description = "The routine entry: its habitGroupId or taskGroupId from getUserRoutines")
            UUID itemGroupId,
            ToolContext toolContext) {
        UUID item = requireItemGroup(itemGroupId, toolContext);
        log.info("AI agent is reading micro-tasks of item {} for user: {}", item, userId(toolContext));
        return focusService.listMicroTasks(loadUser(toolContext), item);
    }

    @Tool(description = "Get everything Focus Mode recorded on one day: the timer cycles that "
            + "completed, and every micro-task with whether it was done. Read-only — unlike "
            + "getItemMicroTasks it creates nothing. Use it for questions about how a day went")
    FocusDayResponseDTO getFocusDay(
            @ToolParam(description = "The day as YYYY-MM-DD. Omit for today", required = false)
            String date,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        LocalDate day = parseDate(date, "date");
        if (day == null) {
            day = UserDateResolver.today(user);
        }
        log.info("AI agent is reading the focus day {} for user: {}", day, userId(toolContext));
        return focusService.getDay(user, day);
    }

    @Tool(description = "Add a micro-task to ONE routine entry, for today. Asking twice for the "
            + "same name returns the existing one instead of duplicating it. pinned=true makes the "
            + "NAME a template that is re-created on every entry the user moves to until it is "
            + "unpinned — only pin when the user asks for something they want kept")
    FocusMicroTaskResponseDTO addMicroTask(
            @ToolParam(description = "The routine entry: its habitGroupId or taskGroupId from getUserRoutines")
            UUID itemGroupId,
            @ToolParam(description = "What to do, in the user's own words. Max 80 characters")
            String name,
            @ToolParam(description = "Keep this name for every entry from now on. Defaults to false", required = false)
            Boolean pinned,
            ToolContext toolContext) {
        UUID item = requireItemGroup(itemGroupId, toolContext);
        log.info("AI agent is adding a micro-task to item {} for user: {}", item, userId(toolContext));
        return focusService.addMicroTask(loadUser(toolContext),
                valid(new CreateMicroTaskRequestDTO(item, name, Boolean.TRUE.equals(pinned))));
    }

    @Tool(description = "Tick or untick ONE micro-task — it toggles, so calling it on a done "
            + "micro-task marks it not done. The id comes from getItemMicroTasks or getFocusDay. "
            + "No XP is involved, unlike checking a routine item")
    FocusMicroTaskResponseDTO toggleMicroTask(
            @ToolParam(description = "The micro-task id from getItemMicroTasks or getFocusDay")
            UUID microTaskId,
            ToolContext toolContext) {
        log.info("AI agent is toggling micro-task {} for user: {}", microTaskId, userId(toolContext));
        return focusService.toggleMicroTask(loadUser(toolContext), microTaskId);
    }

    @Tool(description = "Keep a micro-task for next time, or stop keeping it. Pinning applies to "
            + "the NAME and not to this one row: pinning \"stretch\" pins it on every entry and "
            + "every day, and unpinning it anywhere unpins it everywhere. Tell the user that is "
            + "what will happen before calling this")
    FocusMicroTaskResponseDTO pinMicroTask(
            @ToolParam(description = "The micro-task id from getItemMicroTasks or getFocusDay")
            UUID microTaskId,
            @ToolParam(description = "true to keep the name from now on, false to stop keeping it")
            Boolean pinned,
            ToolContext toolContext) {
        if (pinned == null) {
            throw new IllegalArgumentException(
                    "Missing pinned: send true to keep this micro-task's name, false to stop keeping it");
        }
        log.info("AI agent is setting pinned={} on micro-task {} for user: {}",
                pinned, microTaskId, userId(toolContext));
        return focusService.setPinned(loadUser(toolContext), microTaskId, pinned);
    }

    @Tool(description = "Delete ONE micro-task from today. If it was pinned this ALSO stops "
            + "keeping the name everywhere, because a pinned row that was merely deleted comes "
            + "straight back on the next read. Confirm with the user first")
    Map<String, String> deleteMicroTask(
            @ToolParam(description = "The micro-task id from getItemMicroTasks or getFocusDay")
            UUID microTaskId,
            ToolContext toolContext) {
        log.info("AI agent is deleting micro-task {} for user: {}", microTaskId, userId(toolContext));
        focusService.deleteMicroTask(loadUser(toolContext), microTaskId);
        return Map.of("success", "Micro-task deleted successfully");
    }

    @Tool(description = "Reorder the micro-tasks on ONE routine entry. Send the entry's micro-task "
            + "ids in the order they should now be in, the WHOLE list as getItemMicroTasks "
            + "returned it. Ids that do not belong to the entry are ignored, and anything left out "
            + "keeps its relative order after the ones you sent")
    List<FocusMicroTaskResponseDTO> reorderMicroTasks(
            @ToolParam(description = "The routine entry: its habitGroupId or taskGroupId from getUserRoutines")
            UUID itemGroupId,
            @ToolParam(description = "Every micro-task id of that entry, in the order they should be in")
            List<UUID> ids,
            ToolContext toolContext) {
        UUID item = requireItemGroup(itemGroupId, toolContext);
        log.info("AI agent is reordering the micro-tasks of item {} for user: {}", item, userId(toolContext));
        return focusService.reorderMicroTasks(loadUser(toolContext),
                valid(new ReorderMicroTasksRequestDTO(item, ids)));
    }

    // User configuration
    // Frontend-owned catalogs (packages/theme listOfThemes.ts, packages/state
    // dashboard/widgets.ts) — same vendoring precedent as AiIconCatalog.
    private static final List<String> AVAILABLE_THEMES = List.of(
            "beYou", "beYouDark", "Sunset", "Amethyst", "Midnight",
            "Cyberpunk", "Mocha", "Polar", "Late Latte");
    // Mirrors WIDGET_IDS in the frontend's packages/state/src/dashboard/widgets.ts. A widget missing
    // here is one the assistant never offers, since these are the options getUserConfiguration lists.
    private static final List<String> AVAILABLE_WIDGETS = List.of(
            "worstArea", "constance", "constanceHeatmap", "betterArea", "dailyProgress",
            "fastTips", "levelProgress", "categoryBalance", "moodWeek", "studyToday", "calendarToday");

    @Tool(description = "Get the user's current configuration (name, profile phrase, theme, language, "
            + "timezone, streak/constance mode, XP decay strategy, dashboard widgets) plus the valid "
            + "options for theme and widgets")
    Map<String, Object> getUserConfiguration(ToolContext toolContext) {
        log.info("AI agent is reading configuration for user: {}", userId(toolContext));
        User user = userService.findUserById(userId(toolContext));
        Map<String, Object> current = new java.util.HashMap<>();
        current.put("name", user.getName());
        current.put("perfilPhrase", user.getPerfilPhrase());
        current.put("perfilPhraseAuthor", user.getPerfilPhraseAuthor());
        current.put("theme", user.getThemeInUse());
        current.put("language", user.getLanguageInUse());
        current.put("timezone", user.getTimezone());
        current.put("constanceConfiguration", user.getConstanceConfiguration());
        current.put("xpDecayStrategy", user.getXpDecayStrategy());
        current.put("widgetsInUse", user.getWidgetsIdInUse());
        return Map.of(
                "currentConfiguration", current,
                "availableThemes", AVAILABLE_THEMES,
                "availableWidgets", AVAILABLE_WIDGETS,
                "availableLanguages", List.of("en", "pt"));
    }

    @Tool(description = "Update the user's configuration. PATCH semantics: only send the fields to "
            + "change, omit the rest. theme/widgetsId must come from getUserConfiguration's available "
            + "options (widgetsId REPLACES the whole widget list, in display order); language is en|pt; "
            + "timezone is an IANA zone id. Do not change name/photo unless explicitly asked")
    Map<String, String> updateUserConfiguration(UserEditDTO configUpdate, ToolContext toolContext) {
        log.info("AI agent is updating configuration for user: {}", userId(toolContext));
        userService.editUser(valid(configUpdate), userId(toolContext));
        return Map.of("success", "Configuration updated");
    }

    // Mood and journaling
    @Tool(description = "Record how the user is feeling on a given day, on a 1 to 5 scale where "
            + "1 is awful, 2 bad, 3 okay, 4 good and 5 great. Only call this when the user has "
            + "actually told you how they feel — never infer a number from the tone of the "
            + "conversation, and never record a mood they did not state. Writing a mood leaves "
            + "any journal text for that day untouched")
    Map<String, String> logUserMood(
            @ToolParam(description = "1 to 5, where 1 is awful and 5 is great") Integer mood,
            @ToolParam(description = "The day as yyyy-MM-dd. Omit for today. Future days are refused",
                    required = false) String date,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        // parseDate answers null for an omitted value, which is exactly "they meant today",
        // and today is the user's own day so only we can resolve it.
        LocalDate parsed = parseDate(date, "date");
        LocalDate day = parsed != null ? parsed : UserDateResolver.today(user);
        log.info("AI agent is recording a mood for user: {} on {}", user.getId(), day);
        moodService.setLevel(user, day, valid(new SetMoodLevelDTO(mood)));
        return Map.of("success", "Mood recorded for " + day);
    }

    @Tool(description = "Read back the levels the user has recorded over a range of days, to "
            + "answer questions like how this week went. Returns the date and the 1 to 5 level "
            + "only. It deliberately does NOT return what they wrote in their journal: that text "
            + "is private to them, and if they want you to read a day's entry they will paste it")
    List<Map<String, Object>> getUserMoodHistory(
            @ToolParam(description = "First day as yyyy-MM-dd. Omit for six days before the last day",
                    required = false) String from,
            @ToolParam(description = "Last day as yyyy-MM-dd. Omit for the user's today",
                    required = false) String to,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading mood history for user: {}", user.getId());
        LocalDate start = parseDate(from, "from");
        LocalDate end = parseDate(to, "to");
        return moodService.getRange(user, start, end).stream()
                .map(entry -> {
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("date", entry.date().toString());
                    row.put("mood", entry.mood());
                    // Whether they wrote something, never what. Enough for the assistant to
                    // say "you journaled on four days this week" without reading a word of it.
                    row.put("hasNote", entry.note() != null && !entry.note().isBlank());
                    return row;
                })
                .toList();
    }

    // Calendar: dated one-off tasks and their reminders
    //
    // A calendar task is NOT a Task with a date. A routine task completes only through a routine
    // check and a one-time one deletes itself the next day, so "pay the bill on Friday" created as
    // a routine task has no day, no reminder and is gone by the weekend. These tools are the only
    // way the assistant puts something on a day.

    /** How far back and ahead a title is looked for when the model names no day. */
    private static final int CALENDAR_LOOKBACK_DAYS = 31;
    private static final int CALENDAR_LOOKAHEAD_DAYS = 92;
    /** How many tasks a "which one did you mean" message lists before it stops. */
    private static final int MAX_CALENDAR_CANDIDATES = 40;
    private static final DateTimeFormatter LOCAL_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");

    @Tool(description = "Read the user's calendar over a range of days: calendar tasks (id, title, time, "
            + "reminder, done), the routine of each day and the goals that end that day. Days with none of "
            + "these are left out. At most 62 days. Also says how reminders reach this user. Read only")
    Map<String, Object> getCalendar(
            @ToolParam(description = "First day as yyyy-MM-dd. Omit for the user's today", required = false) String from,
            @ToolParam(description = "Last day as yyyy-MM-dd. Omit for six days after the first", required = false) String to,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        LocalDate askedFrom = parseDate(from, "from");
        LocalDate askedTo = parseDate(to, "to");
        LocalDate start = askedFrom != null ? askedFrom
                : askedTo != null ? askedTo.minusDays(6) : UserDateResolver.today(user);
        LocalDate end = askedTo != null ? askedTo : start.plusDays(6);
        log.info("AI agent is reading the calendar for user: {} from {} to {}", user.getId(), start, end);

        CalendarOverviewDTO overview = calendarService.getOverview(user, start, end);
        ZoneId zone = UserDateResolver.zoneOf(user);
        List<Map<String, Object>> days = overview.days().stream()
                .filter(day -> !day.tasks().isEmpty() || !day.routines().isEmpty() || !day.goals().isEmpty())
                .map(day -> calendarDayRow(day, zone))
                .toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("today", overview.today().toString());
        result.put("from", overview.from().toString());
        result.put("to", overview.to().toString());
        result.put("days", days);
        result.put("reminders", reminderChannels(user));
        return result;
    }

    @Tool(description = "Put a one-off task on the user's calendar: a day, optionally a time, and a reminder. "
            + "For anything tied to a date (pay a bill on Friday, dentist tomorrow at 15:00, remind me to...). "
            + "Not for something that repeats: that is a routine task (createUserTask) inside a routine. "
            + "Asking twice for the same title, day and time returns the open task already there instead of "
            + "a copy. No XP until it is completed")
    Map<String, Object> createCalendarTask(
            @ToolParam(description = "What to do, 2 to 255 characters, in the user's words") String title,
            @ToolParam(description = "The day as yyyy-MM-dd. Omit for the user's today", required = false) String date,
            @ToolParam(description = "The time as HH:mm. Omit for a task with no time, which reminds at the "
                    + "user's default reminder time", required = false) String time,
            @ToolParam(description = "How many minutes before the time the reminder comes. The app offers 0, 15, "
                    + "30, 60, 120 and 1440 (a day before); up to 10080. Omit for none", required = false)
            Integer advanceMinutes,
            @ToolParam(description = "A longer note, up to 1000 characters. Omit for none", required = false) String note,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        LocalDate parsed = parseDate(date, "date");
        LocalDate day = parsed != null ? parsed : UserDateResolver.today(user);
        LocalTime at = time == null || time.isBlank() ? null : parseTime(time, "time").truncatedTo(ChronoUnit.MINUTES);
        CalendarTaskRequestDTO request = valid(new CalendarTaskRequestDTO(title, note, day, at, advanceMinutes));
        log.info("AI agent is creating a calendar task for user: {} on {}", user.getId(), day);

        // A model that repeats its own call (a retry, a second turn that "makes sure") would
        // otherwise leave two reminders for one bill. Same title, day and time, still open: the
        // one already there is the answer.
        String wanted = request.title().strip();
        CalendarTaskResponseDTO existing = calendarService.tasksBetween(user, day, day).stream()
                .filter(task -> !task.completed()
                        && task.title().equalsIgnoreCase(wanted)
                        && Objects.equals(task.time(), at))
                .findFirst()
                .orElse(null);
        ZoneId zone = UserDateResolver.zoneOf(user);
        Map<String, Object> result = new LinkedHashMap<>();
        if (existing != null) {
            result.put("success", "This task was already on the calendar; nothing new was created");
            result.put("task", calendarTaskRow(existing, zone));
        } else {
            result.put("success", "Calendar task created");
            result.put("task", calendarTaskRow(calendarService.create(user, request), zone));
        }
        result.put("reminders", reminderChannels(user));
        return result;
    }

    @Tool(description = "Change a calendar task, by id or by title. Only send what changes: every field left "
            + "out keeps its value. Moving the day, the time or the advance notice re-arms the reminder. "
            + "Done or not is changed with completeCalendarTask, not here")
    Map<String, Object> editCalendarTask(
            @ToolParam(description = "The task: its id from getCalendar, or its title as the user said it") String task,
            @ToolParam(description = "The day the task is on now, as yyyy-MM-dd. Only needed when two tasks "
                    + "share the title", required = false) String onDate,
            @ToolParam(description = "New title. Omit to keep it", required = false) String title,
            @ToolParam(description = "New day as yyyy-MM-dd. Omit to keep it", required = false) String date,
            @ToolParam(description = "New time as HH:mm. Omit to keep it", required = false) String time,
            @ToolParam(description = "true takes the time off, leaving a task for the whole day. Omit otherwise",
                    required = false) Boolean clearTime,
            @ToolParam(description = "New advance notice in minutes, 0 for none. Omit to keep it", required = false)
            Integer advanceMinutes,
            @ToolParam(description = "New note. Omit to keep it", required = false) String note,
            @ToolParam(description = "true removes the note. Omit otherwise", required = false) Boolean clearNote,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        CalendarTaskResponseDTO current = resolveCalendarTask(task, onDate, user);
        log.info("AI agent is editing calendar task {} for user: {}", current.id(), user.getId());

        // PATCH on top of a PUT. The REST body replaces every field, so a null time there means
        // "untimed"; a model that leaves the time out means "as it was", and reading it that way
        // is what keeps a renamed dentist appointment at 15:00. Removing is asked for by name.
        LocalDate newDate = parseDate(date, "date");
        LocalTime newTime;
        if (Boolean.TRUE.equals(clearTime)) {
            newTime = null;
        } else if (time != null && !time.isBlank()) {
            newTime = parseTime(time, "time").truncatedTo(ChronoUnit.MINUTES);
        } else {
            newTime = current.time();
        }
        String newNote = Boolean.TRUE.equals(clearNote) ? null
                : note != null && !note.isBlank() ? note : current.note();
        CalendarTaskRequestDTO request = valid(new CalendarTaskRequestDTO(
                title != null && !title.isBlank() ? title : current.title(),
                newNote,
                newDate != null ? newDate : current.date(),
                newTime,
                advanceMinutes != null ? advanceMinutes : current.advanceMinutes()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", "Calendar task updated");
        result.put("task", calendarTaskRow(calendarService.update(user, current.id(), request),
                UserDateResolver.zoneOf(user)));
        return result;
    }

    @Tool(description = "Mark a calendar task done, or open it again, by id or by title. Done pays the user "
            + "10 XP and opening it again takes those back. Only when the user says they did it, or asks to "
            + "undo that. Marking a done task done changes nothing")
    Map<String, Object> completeCalendarTask(
            @ToolParam(description = "The task: its id from getCalendar, or its title as the user said it") String task,
            @ToolParam(description = "The day the task is on, as yyyy-MM-dd. Only needed when two tasks share "
                    + "the title", required = false) String onDate,
            @ToolParam(description = "true marks it done, false opens it again. Omit for true", required = false)
            Boolean done,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        CalendarTaskResponseDTO current = resolveCalendarTask(task, onDate, user);
        boolean wanted = done == null || done;
        ZoneId zone = UserDateResolver.zoneOf(user);
        Map<String, Object> result = new LinkedHashMap<>();

        // The endpoint toggles. A model asked to "mark it done" on a task that already is would
        // flip it back open and take the XP away, so the state asked for is compared first.
        if (current.completed() == wanted) {
            result.put("success", wanted ? "Already done; nothing changed" : "Already open; nothing changed");
            result.put("task", calendarTaskRow(current, zone));
            result.put("xpChange", 0);
            return result;
        }
        log.info("AI agent is marking calendar task {} {} for user: {}", current.id(),
                wanted ? "done" : "open", user.getId());
        CalendarTaskCompletionDTO toggled = calendarService.toggleComplete(user, current.id());
        result.put("success", wanted ? "Calendar task done" : "Calendar task open again");
        result.put("task", calendarTaskRow(toggled.task(), zone));
        result.put("xpChange", wanted ? toggled.task().xpAwarded() : -current.xpAwarded());
        return result;
    }

    @Tool(description = "Delete a calendar task, by id or by title. XP it already paid stays paid. "
            + "Confirm with the user first")
    Map<String, String> deleteCalendarTask(
            @ToolParam(description = "The task: its id from getCalendar, or its title as the user said it") String task,
            @ToolParam(description = "The day the task is on, as yyyy-MM-dd. Only needed when two tasks share "
                    + "the title", required = false) String onDate,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        CalendarTaskResponseDTO current = resolveCalendarTask(task, onDate, user);
        log.info("AI agent is deleting calendar task {} for user: {}", current.id(), user.getId());
        calendarService.delete(user, current.id());
        return Map.of("success", "Deleted \"" + current.title() + "\" on " + current.date());
    }

    /**
     * The calendar task the model meant, from an id or from a title.
     *
     * <p>Same reasoning as {@link #resolveGoalId}: a title is something the user said, and models
     * invent ids. The title is matched in the given day, or about a month back and three months
     * ahead when no day came, exactly first and then as a unique substring. Two hits is never a
     * guess: the message lists them so the next call can send the id or the day.
     */
    private CalendarTaskResponseDTO resolveCalendarTask(String sent, String onDate, User user) {
        String trimmed = sent == null ? "" : sent.trim();
        LocalDate day = parseDate(onDate, "onDate");
        LocalDate today = UserDateResolver.today(user);
        List<CalendarTaskResponseDTO> candidates = day != null
                ? calendarService.tasksBetween(user, day, day)
                : calendarService.tasksBetween(user,
                        today.minusDays(CALENDAR_LOOKBACK_DAYS), today.plusDays(CALENDAR_LOOKAHEAD_DAYS));

        if (!trimmed.isEmpty()) {
            UUID id = parseUuidOrNull(trimmed);
            if (id != null) {
                for (CalendarTaskResponseDTO candidate : candidates) {
                    if (candidate.id().equals(id)) {
                        return candidate;
                    }
                }
                // An id from getCalendar can sit outside the window titles are matched in.
                try {
                    return calendarService.get(user, id);
                } catch (BusinessException notFound) {
                    // Falls through to the list of what is there.
                }
            } else {
                List<CalendarTaskResponseDTO> exact = candidates.stream()
                        .filter(c -> c.title().equalsIgnoreCase(trimmed))
                        .toList();
                if (exact.size() == 1) {
                    return exact.get(0);
                }
                String lowered = trimmed.toLowerCase(Locale.ROOT);
                List<CalendarTaskResponseDTO> hits = !exact.isEmpty() ? exact : candidates.stream()
                        .filter(c -> c.title().toLowerCase(Locale.ROOT).contains(lowered))
                        .toList();
                if (hits.size() == 1) {
                    return hits.get(0);
                }
                if (hits.size() > 1) {
                    throw new IllegalArgumentException("More than one calendar task matches '" + trimmed
                            + "'. Send the id, or the day as onDate. They are: " + describeCalendarTasks(hits));
                }
            }
        }
        String where = day != null ? "on " + day
                : "between " + today.minusDays(CALENDAR_LOOKBACK_DAYS) + " and " + today.plusDays(CALENDAR_LOOKAHEAD_DAYS);
        String message = candidates.isEmpty()
                ? "No calendar task matches '" + trimmed + "': the user has no calendar tasks " + where
                        + ". Do not invent an id; ask the user, or read another range with getCalendar"
                : "No calendar task matches '" + trimmed + "' " + where + ". Do not invent an id or create "
                        + "a replacement. The tasks there are: " + describeCalendarTasks(candidates);
        throw new BusinessException(ErrorKey.CALENDAR_TASK_NOT_FOUND, message);
    }

    private static UUID parseUuidOrNull(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String describeCalendarTasks(List<CalendarTaskResponseDTO> tasks) {
        String listed = tasks.stream()
                .limit(MAX_CALENDAR_CANDIDATES)
                .map(task -> task.title() + " (" + task.date()
                        + (task.time() == null ? "" : " " + task.time().format(HOUR_MINUTE))
                        + (task.completed() ? ", done" : "") + ") -> " + task.id())
                .collect(Collectors.joining("; "));
        return tasks.size() > MAX_CALENDAR_CANDIDATES
                ? listed + "; and " + (tasks.size() - MAX_CALENDAR_CANDIDATES) + " more"
                : listed;
    }

    /**
     * One task as the model reads it. The reminder is given in the user's own clock, because the
     * stored instant is UTC and a model that reads "12:00Z" tells a person in Sao Paulo the wrong
     * hour. A done task has no reminder left to describe.
     */
    private static Map<String, Object> calendarTaskRow(CalendarTaskResponseDTO task, ZoneId zone) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", task.id());
        row.put("title", task.title());
        row.put("date", task.date().toString());
        row.put("time", task.time() == null ? null : task.time().format(HOUR_MINUTE));
        if (task.advanceMinutes() > 0) {
            row.put("advanceMinutes", task.advanceMinutes());
        }
        if (task.note() != null) {
            row.put("note", task.note());
        }
        row.put("done", task.completed());
        if (!task.completed() && task.notifyAt() != null) {
            row.put("reminderAt", task.notifyAt().atZone(zone).format(LOCAL_MINUTE));
        }
        return row;
    }

    /**
     * One day of the overview, without the mood. The mood tools carry their own rules about when
     * a level may be read and talked about, and a calendar read is not where to bypass them.
     */
    private static Map<String, Object> calendarDayRow(CalendarDayDTO day, ZoneId zone) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("date", day.date().toString());
        row.put("weekday", day.date().getDayOfWeek().toString());
        if (!day.tasks().isEmpty()) {
            row.put("tasks", day.tasks().stream().map(task -> calendarTaskRow(task, zone)).toList());
        }
        if (!day.routines().isEmpty()) {
            row.put("routines", day.routines().stream().map(Tools::calendarRoutineLine).toList());
        }
        if (!day.goals().isEmpty()) {
            row.put("goalsEnding", day.goals().stream()
                    .map(goal -> goal.name() + (goal.complete() ? " (complete)" : ""))
                    .toList());
        }
        return row;
    }

    private static String calendarRoutineLine(CalendarRoutineDTO routine) {
        if (routine.source() == CalendarRoutineSource.SNAPSHOT && routine.totalItems() != null) {
            return routine.name() + ": " + routine.checkedItems() + " of " + routine.totalItems() + " done";
        }
        return routine.name() + ": scheduled";
    }

    private Map<String, Object> reminderChannels(User user) {
        ReminderSettings settings = notificationPreferencesService.reminderSettings(user.getId());
        Map<String, Object> channels = new LinkedHashMap<>();
        channels.put("browser", settings.web());
        channels.put("email", settings.email());
        channels.put("defaultTime", settings.defaultTime().format(HOUR_MINUTE));
        return channels;
    }

    // Quick notes (the Ideas board)
    @Tool(description = "Put an idea on the user's Ideas board (/ideas) as a post-it note, in their own words. "
            + "For a raw thought to keep for later, not a to-do: use createUserTask when they want a task. "
            + "The note lands in the board's first free spot, in front. No XP. Fails when the board already "
            + "holds 200 notes: tell the user to archive some")
    Map<String, Object> createQuickNote(
            @ToolParam(description = "The note's text, 1 to 500 characters. Keep the user's wording") String text,
            @ToolParam(description = "Optional: YELLOW, PINK, BLUE, GREEN, PURPLE or ORANGE. Omit for YELLOW",
                    required = false) String color,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is creating a quick note for user: {}", user.getId());
        QuickNoteResponseDTO note = quickNoteService.create(user,
                valid(new QuickNoteCreateRequestDTO(text, parseNoteColor(color), null, null)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", "Note added to the Ideas board");
        result.put("id", note.id());
        result.put("color", note.color());
        return result;
    }

    @Tool(description = "Read the notes on the user's Ideas board (/ideas): id, text and colour of each, back to "
            + "front. Archived notes are not included. Read only")
    List<Map<String, Object>> getQuickNotes(ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading quick notes for user: {}", user.getId());
        return quickNoteService.listActive(user).stream()
                .map(note -> {
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("id", note.id());
                    row.put("text", note.text());
                    row.put("color", note.color());
                    return row;
                })
                .toList();
    }

    /**
     * Null and blank mean "no colour asked for", which the service turns into yellow. Any letter
     * case binds; anything else comes back naming the six it could have been.
     */
    private static QuickNoteColor parseNoteColor(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return QuickNoteColor.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid color \"" + value + "\": use one of "
                    + Arrays.toString(QuickNoteColor.values()) + ", or omit it for YELLOW");
        }
    }

    // Study notebook
    @Tool(description = "List the user's study notebook topics: for each, its progress as subtopics "
            + "done of total, the page to study next, and how many flashcards are due. Read only")
    List<Map<String, Object>> listStudyTopics(ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is listing study topics for user: {}", user.getId());
        return notebookPageService.home(user).topics().stream()
                .map(topic -> {
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("title", topic.title());
                    row.put("done", topic.progress().done());
                    row.put("total", topic.progress().total());
                    row.put("next", topic.next() == null ? null : topic.next().title());
                    row.put("cardsDue", topic.cardsDue());
                    return row;
                })
                .toList();
    }

    // Every board tool takes the board the same way: a page id (the route the user is on carries
    // one) or the board page's exact title. StudyBoardEditor turns names into rows and refuses to
    // guess between two pages or two nodes with the same name.
    @Tool(description = "Read one roadmap board: its page nodes in path order (each with status, and progress when "
            + "the node has a board of its own), the links between them by title, and its sections. Read only. "
            + "Call it before changing a board, so you use the node titles that are really there")
    Map<String, Object> getStudyBoard(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading a study board for user: {}", user.getId());
        return studyBoardEditor.read(user, board);
    }

    @Tool(description = "Add a node to a roadmap board. The node becomes a new page under the board's page, on "
            + "the board's next free spot. With after, it is also linked after that node (study after first)")
    Map<String, String> addStudyNode(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "Title of the new node, max 255 characters") String nodeTitle,
            @ToolParam(description = "Optional: the node the new one comes after on the path", required = false) String after,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is adding a study node for user: {}", user.getId());
        return studyBoardEditor.addNode(user, board, nodeTitle, after);
    }

    @Tool(description = "Rename a node or change its icon. A page node's title is its page's title, so the page is "
            + "renamed everywhere it shows. A section can only be renamed")
    Map<String, String> editStudyNode(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "A node on that board: its title as getStudyBoard lists it, or its id") String node,
            @ToolParam(description = "Optional: the new title, max 255 characters", required = false) String newTitle,
            @ToolParam(description = "Optional: an icon id from the icon catalog, or \"none\" to remove the icon", required = false) String icon,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is editing a study node for user: {}", user.getId());
        return studyBoardEditor.editNode(user, board, node, newTitle, icon);
    }

    @Tool(description = "Set the status of a node's page, or of the board page itself when node is left out. "
            + "TO_STUDY, STUDYING or DONE hold it by hand; AUTO lets a page with its own board follow its nodes. "
            + "A page reaching DONE for the first time awards XP, so only on the user's explicit request")
    Map<String, Object> setStudyNodeStatus(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "Optional: the node, by title or id. Leave out for the board page itself", required = false) String node,
            @ToolParam(description = "TO_STUDY, STUDYING, DONE or AUTO") String status,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is setting a study status for user: {}", user.getId());
        return studyBoardEditor.setStatus(user, board, node, status);
    }

    @Tool(description = "Link two page nodes on a board: study from before to. Links only order the path; "
            + "they do not move nodes")
    Map<String, String> connectStudyNodes(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "The node studied first, by title or id") String from,
            @ToolParam(description = "The node studied after it, by title or id") String to,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is linking study nodes for user: {}", user.getId());
        return studyBoardEditor.connect(user, board, from, to);
    }

    @Tool(description = "Remove the link from one page node to another on a board. Both nodes stay")
    Map<String, String> disconnectStudyNodes(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "Where the link starts, by title or id") String from,
            @ToolParam(description = "Where the link ends, by title or id") String to,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is unlinking study nodes for user: {}", user.getId());
        return studyBoardEditor.disconnect(user, board, from, to);
    }

    @Tool(description = "Take a node off a board. By default its page and notes stay in the tree. deletePage true "
            + "also deletes the page, its notes and every page under it: only when the user asked to delete the "
            + "page, after confirming. A page linked from another topic is only unlinked, never deleted")
    Map<String, String> removeStudyNode(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "A node on that board: its title as getStudyBoard lists it, or its id") String node,
            @ToolParam(description = "Optional: true to delete the page too. Defaults to false", required = false) Boolean deletePage,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is removing a study node for user: {}", user.getId());
        return studyBoardEditor.remove(user, board, node, Boolean.TRUE.equals(deletePage));
    }

    @Tool(description = "FULL RESTRUCTURE of a board's path: the page nodes in the order given become one path, "
            + "first to last, laid out three to a row. Every existing link is REPLACED by that path, so a branch "
            + "disappears. Every page node of the board goes in the order exactly once. Confirm first")
    Map<String, String> reorderStudyBoard(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "Every page node of the board, by title or id, in the new order") List<String> order,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reordering a study board for user: {}", user.getId());
        return studyBoardEditor.reorder(user, board, order);
    }

    @Tool(description = "Add notes at the end of a node's page, or of the board page itself when node is left out. "
            + "Markdown: paragraphs, headings, bullet and numbered lists, bold, italic, code. Appends only: "
            + "nothing already written is changed")
    Map<String, String> addStudyNotes(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "Optional: the node whose page gets the notes. Leave out for the board page", required = false) String node,
            @ToolParam(description = "The notes, in markdown, max 20000 characters") String markdown,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is adding study notes for user: {}", user.getId());
        return studyBoardEditor.appendNotes(user, board, node, markdown);
    }

    @Tool(description = "Draft flashcards with the study AI and save them to a node's page, or to the board page when node "
            + "is left out: the same as \"Draft with AI\" on the page's cards block. It reads the page's notes and sources, "
            + "or only focus when given. Each call is a model call on the notebook's hourly AI quota, so only when the user "
            + "asks for cards, and one page per request unless they named several. Returns the questions it wrote")
    Map<String, Object> generateStudyCards(
            @ToolParam(description = "The board: the page id from the route the user is on (/notebook/<id>), or the exact title of the topic or page that holds the board") String board,
            @ToolParam(description = "Optional: the node whose page gets the cards, by title or id. Leave out for the board page", required = false) String node,
            @ToolParam(description = "Optional: how many cards, 1 to 12. Defaults to 6", required = false) Integer count,
            @ToolParam(description = "Optional: a passage or subject to draft from instead of the whole page, max 8000 characters", required = false) String focus,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is drafting study cards for user: {}", user.getId());
        return studyBoardEditor.generateCards(user, board, node, count, focus);
    }

    // Diagrams. The model fills a spec and the app draws it; ToolDisplay carries the cleaned spec
    // (and for addStudyDiagram the page) to the finished event, so the chat can draw it as a card.
    @Tool(description = "Draw a diagram in this chat for the user: steps and decisions, a hierarchy, a cycle, messages "
            + "between actors, layers or a timeline. The app draws it from the spec, with the theme's colors. Nothing "
            + "is saved. Use it when the user asks to draw, see or visualize something, or when a picture explains "
            + "clearly better than text. Read only")
    Map<String, String> showDiagram(
            @ToolParam(description = "The diagram. Labels a few words each, a detail only when it adds something, "
                    + "usually 3 to 12 nodes, tones only where they mean something") DiagramSpec diagram,
            ToolContext toolContext) {
        log.info("AI agent is showing a diagram for user: {}", userId(toolContext));
        DiagramSpec drawn = studyDiagramEditor.show(diagram);
        ToolDisplay display = ToolDisplay.of(toolContext);
        if (display != null) display.diagram(drawn);
        return Map.of("success", "The diagram \"" + drawn.title() + "\" (" + drawn.kind() + ", "
                + drawn.nodes().size() + " nodes) is on the user's screen. Do not repeat it as a list. It is not "
                + "saved; addStudyDiagram puts it on a page if the user asks");
    }

    @Tool(description = "Add a diagram at the end of a notebook page, as a diagram block the user can open, edit "
            + "and export. Only when the user asks to save a diagram or names a page for it. Appends only: nothing "
            + "already on the page changes")
    Map<String, String> addStudyDiagram(
            @ToolParam(description = "The page: the page id from the route the user is on (/notebook/<id>), or the exact title of the page") String page,
            @ToolParam(description = "The diagram. Labels a few words each, a detail only when it adds something, "
                    + "usually 3 to 12 nodes, tones only where they mean something") DiagramSpec diagram,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is adding a diagram to a study page for user: {}", user.getId());
        StudyDiagramEditor.Added added = studyDiagramEditor.add(user, page, diagram);
        ToolDisplay display = ToolDisplay.of(toolContext);
        if (display != null) {
            display.diagram(added.diagram());
            display.page(added.pageId(), added.pageTitle());
        }
        return Map.of("success", "Added the diagram \"" + added.diagram().title() + "\" at the end of \""
                + added.pageTitle() + "\"");
    }

    @Tool(description = "What the user could study today in their notebook: the page they last opened "
            + "and what is being studied in it, plus flashcards due per topic and their review streak. Read only")
    Map<String, Object> getStudyPlanForToday(ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading the study plan for user: {}", user.getId());
        HomeResponseDTO home = notebookPageService.home(user);
        Map<String, Object> plan = new LinkedHashMap<String, Object>();
        if (home.continueStudying() != null) {
            plan.put("continuePage", home.continueStudying().title());
            plan.put("continueTopic", home.continueStudying().topicTitle());
            plan.put("studyingInside", home.continueStudying().studyingTitle());
        }
        plan.put("cardsDue", home.review().due());
        plan.put("cardsDueByTopic", home.review().byTopic().stream()
                .map(t -> Map.of("topic", t.title(), "due", t.due())).toList());
        plan.put("reviewStreakDays", home.review().streak());
        return plan;
    }

    // Study cycles. A subject is a notebook topic or any page inside one, by exact title or id;
    // StudyCycleAssistant refuses a name that matches nothing, or several pages (naming the topic
    // each lives in), the way the board tools do.
    @Tool(description = "Today's study cycle plan: per cycle with minutes today, the blocks that fit the day in "
            + "order (subject as \"Topic › Area\" when it lives inside a topic, TIME or GOAL, the concept to understand, "
            + "minutes done of planned, clock times when "
            + "the day has a start time) and the blocks already closed today. Read only")
    Map<String, Object> getStudyToday(ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading today's study cycles for user: {}", user.getId());
        return studyCycleAssistant.today(user);
    }

    @Tool(description = "List the user's active study cycles: name, lap number, blocks closed of total, minutes "
            + "this lap, concepts understood this lap and today's minutes. Read only")
    List<Map<String, Object>> listStudyCycles(ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is listing study cycles for user: {}", user.getId());
        return studyCycleAssistant.list(user);
    }

    @Tool(description = "Create a study cycle (ciclo de estudos): a queue of study blocks over subjects, each a "
            + "notebook topic or an area (page) inside one, laid out by the same planner as the editor from each "
            + "subject's importance and mastery and the week's minutes. Subjects never overlap: one inside another, "
            + "here or in another active cycle, is refused. Confirm the subjects and the week first")
    Map<String, Object> createStudyCycle(
            @ToolParam(description = "Cycle name, max 80 characters") String name,
            @ToolParam(description = "Study minutes per weekday, 0 to 720 in steps of 5, with an optional startTime "
                    + "HH:mm. Days left out are rest days") List<StudyCycleAssistant.DayInput> days,
            @ToolParam(description = "1 to 30 subjects (a topic or a page inside one), by exact title or id, each "
                    + "with importance and mastery 1 to 5 (more importance and less mastery get more minutes)")
            List<StudyCycleAssistant.TopicInput> topics,
            @ToolParam(description = "Optional: longest block in minutes, 15 to 240. Defaults to 90", required = false)
            Integer maxBlockMinutes,
            @ToolParam(description = "Optional: GOAL (each block aims at understanding the topic's next roadmap page) "
                    + "or TIME (minutes only). Defaults to GOAL", required = false) String defaultMode,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is creating a study cycle for user: {}", user.getId());
        return studyCycleAssistant.create(user, name, days, topics, maxBlockMinutes, defaultMode);
    }

    @Tool(description = "Log study done outside the app on a notebook topic or a page inside one (a class, a book, "
            + "exercises on paper). The minutes go at once into the study cycle subject it is, or lives inside. Only "
            + "for study the user said they did")
    Map<String, Object> logStudySession(
            @ToolParam(description = "The subject studied: a notebook topic or a page inside one, by exact title or id")
            String topic,
            @ToolParam(description = "Minutes studied, 1 to 600") Integer minutes,
            @ToolParam(description = "Optional: a short note, max 200 characters", required = false) String note,
            @ToolParam(description = "Optional: the day as yyyy-MM-dd, within the last 30 days. Omit for today",
                    required = false) String date,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is logging a study session for user: {}", user.getId());
        return studyCycleAssistant.logSession(user, topic, minutes, note, date);
    }

    @Tool(description = "One active study cycle in full: id, name, default mode, longest block, the week (minutes and "
            + "start time per weekday), the subjects with importance and mastery, and every block of the lap with its "
            + "number, subject, mode, concept, minutes done of planned, state and note. Read it before editing. Read only")
    Map<String, Object> getStudyCycle(
            @ToolParam(description = "The cycle's name (any case) or id") String cycle,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is reading a study cycle for user: {}", user.getId());
        return studyCycleAssistant.detail(user, cycle);
    }

    @Tool(description = "Change a study cycle's settings: name, week, subjects, longest block or default mode. "
            + "Whatever is left out stays as it is. The planner lays the blocks out again when the week's total, the "
            + "longest block or the subjects change, and blocks of a subject that stays keep their progress. Confirm "
            + "the change with the user first")
    Map<String, Object> editStudyCycle(
            @ToolParam(description = "The cycle's name (any case) or id") String cycle,
            @ToolParam(description = "Optional: the new name, max 80 characters", required = false) String name,
            @ToolParam(description = "Optional: only the weekdays that change. Minutes 0 to 720 in steps of 5 (0 makes it "
                    + "a rest day) and startTime HH:mm, or \"none\" to take the start time away. A field left out "
                    + "keeps its value, and days not sent stay as they are", required = false)
            List<StudyCycleAssistant.DayInput> days,
            @ToolParam(description = "Optional: the WHOLE new list of subjects, in order (a topic or a page inside one, "
                    + "by exact title or id). A subject left out leaves the cycle. Importance and mastery 1 to 5; left "
                    + "out, a subject already in the cycle keeps its own. Call getStudyCycle first for the current list",
                    required = false)
            List<StudyCycleAssistant.TopicInput> topics,
            @ToolParam(description = "Optional: longest block in minutes, 15 to 240", required = false)
            Integer maxBlockMinutes,
            @ToolParam(description = "Optional: GOAL or TIME, the mode new blocks get", required = false)
            String defaultMode,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is editing a study cycle for user: {}", user.getId());
        return studyCycleAssistant.edit(user, cycle, name, days, topics, maxBlockMinutes, defaultMode);
    }

    @Tool(description = "Change one block of a study cycle, by its number in the queue (getStudyCycle lists them): "
            + "its mode, its planned minutes, the concept to understand, whether the quiz is required, its note. "
            + "Whatever is left out stays as it is")
    Map<String, Object> editStudyBlock(
            @ToolParam(description = "The cycle's name (any case) or id") String cycle,
            @ToolParam(description = "The block's number in the queue, from 1") Integer block,
            @ToolParam(description = "Optional: GOAL (a concept to understand) or TIME (minutes only)", required = false)
            String mode,
            @ToolParam(description = "Optional: planned minutes, 5 to 600", required = false) Integer plannedMinutes,
            @ToolParam(description = "Optional: the concept, which makes it a GOAL block: a page inside the block's "
                    + "subject by exact title or id, or NEXT for whatever the roadmap says is next when its turn "
                    + "comes", required = false) String concept,
            @ToolParam(description = "Optional: true to also require the page's quiz on a GOAL block", required = false)
            Boolean requireQuiz,
            @ToolParam(description = "Optional: a note, max 200 characters; an empty string removes it", required = false)
            String note,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is editing a study cycle block for user: {}", user.getId());
        return studyCycleAssistant.editBlock(user, cycle, block, mode, plannedMinutes, concept, requireQuiz, note);
    }

    @Tool(description = "Archive a study cycle: it leaves the list and its subjects are free for another cycle, and "
            + "its history stays in the account. It cannot be reopened. Confirm the cycle's name with the user first")
    Map<String, Object> archiveStudyCycle(
            @ToolParam(description = "The cycle's name (any case) or id") String cycle,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is archiving a study cycle for user: {}", user.getId());
        return studyCycleAssistant.archive(user, cycle);
    }

    @Tool(description = "Delete a study cycle for good, with its blocks, laps and history. Pomodoros and logged "
            + "sessions stay in the account. Only when the user asks to delete it, and confirm the cycle's name "
            + "first; if they may want the history, offer archiveStudyCycle instead")
    Map<String, Object> deleteStudyCycle(
            @ToolParam(description = "The cycle's name (any case) or id") String cycle,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is deleting a study cycle for user: {}", user.getId());
        return studyCycleAssistant.delete(user, cycle);
    }

    @Tool(description = "The study sessions the user logged by hand over the last days, oldest first: id, date, "
            + "subject, page, minutes, note and the cycle that got the minutes. Pomodoros are not listed. Read only")
    Map<String, Object> listStudySessions(
            @ToolParam(description = "Optional: how many days back, today included, 1 to 31. Defaults to 7",
                    required = false) Integer days,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is listing study sessions for user: {}", user.getId());
        return studyCycleAssistant.sessions(user, days);
    }

    @Tool(description = "Delete a study session the user logged by hand, by its id (listStudySessions lists them). "
            + "Its minutes come off the cycle's lap if that lap is still running. To correct a session, delete it "
            + "and log it again with logStudySession. Pomodoros cannot be deleted here. Confirm with the user first")
    Map<String, Object> deleteStudySession(
            @ToolParam(description = "The session's id") String sessionId,
            ToolContext toolContext) {
        User user = loadUser(toolContext);
        log.info("AI agent is deleting a study session for user: {}", user.getId());
        return studyCycleAssistant.deleteSession(user, sessionId);
    }

    // Feedback
    @Tool(description = "Send feedback to the Beyou team on the user's behalf (bug report, feature "
            + "request or anything else). Only call when the user explicitly asks to send feedback, "
            + "and confirm the final text with them first — the body must be the user's words, not "
            + "your own summary. The user gets an acknowledgement email")
    Map<String, String> submitUserFeedback(
            @ToolParam(description = "BUG | FEATURE_REQUEST | OTHER") FeedbackCategory category,
            @ToolParam(description = "The feedback text, in the user's own words") String body,
            ToolContext toolContext) {
        log.info("AI agent is submitting feedback for user: {}", userId(toolContext));
        FeedbackContextDTO context = new FeedbackContextDTO(
                currentPage(toolContext), null, "agent", null, null);
        feedbackService.submitFeedback(
                valid(new CreateFeedbackRequestDTO(category, body, context)),
                userId(toolContext));
        return Map.of("success", "Feedback submitted to the Beyou team");
    }
}
