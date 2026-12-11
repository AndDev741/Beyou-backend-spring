package beyou.beyouapp.backend.domain.aiAgent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import beyou.beyouapp.backend.domain.aiAgent.dto.AgentEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * The rule a model cannot argue with: after a turn has read a mail or a Google Calendar event,
 * which somebody else wrote, the tools that change or delete things in Beyou do not run until
 * the person speaks again. This is the last thing standing between a hostile mail and somebody's
 * routines, so it is tested where it is enforced, in the callback every tool call goes through.
 */
class OutsideContentGuardTest {

    @Test
    @DisplayName("every tool the guard names is a tool the assistant really has")
    void theListsNameRealTools() {
        List<String> tools = AgentToolCountTest.allToolNames();

        assertThat(tools).containsAll(OutsideContentGuard.ALLOWED_AFTER_OUTSIDE_CONTENT);
        assertThat(tools).containsAll(OutsideContentGuard.READS_OUTSIDE_CONTENT);
        assertThat(OutsideContentGuard.ALLOWED_AFTER_OUTSIDE_CONTENT)
                .as("reading more outside content stays possible in the same turn")
                .containsAll(OutsideContentGuard.READS_OUTSIDE_CONTENT);
    }

    @Test
    @DisplayName("nothing that edits, deletes, completes or remembers is on the allow-list")
    void nothingDestructiveIsAllowed() {
        assertThat(OutsideContentGuard.ALLOWED_AFTER_OUTSIDE_CONTENT).noneMatch(name ->
                name.startsWith("delete") || name.startsWith("edit") || name.startsWith("update")
                        || name.startsWith("remove") || name.startsWith("complete") || name.startsWith("check")
                        || name.startsWith("remember") || name.startsWith("clear") || name.startsWith("archive")
                        || name.startsWith("set") || name.startsWith("send"));
    }

    @Test
    @DisplayName("a turn that read nothing from outside refuses nothing")
    void aTurnWithoutOutsideContentIsUntouched() {
        OutsideContentGuard guard = new OutsideContentGuard();

        assertThat(guard.refuses("deleteHabit")).isFalse();
        assertThat(guard.outsideContentRead()).isFalse();
    }

    @Test
    @DisplayName("once outside content was read, a deleting tool is refused and a reading one is not")
    void afterReadingTheGuardHolds() {
        OutsideContentGuard guard = new OutsideContentGuard();
        ToolContext context = new ToolContext(Map.of(OutsideContentGuard.KEY, guard));

        OutsideContentGuard.markRead(context);

        assertThat(guard.refuses("deleteHabit")).isTrue();
        assertThat(guard.refuses("rememberAboutUser")).isTrue();
        assertThat(guard.refuses("aToolAddedNextYear")).as("unknown means refused").isTrue();
        assertThat(guard.refuses("getUserHabits")).isFalse();
        assertThat(guard.refuses("queueEmail")).isFalse();
        assertThat(guard.refuses("createCalendarTask")).isFalse();
    }

    @Test
    @DisplayName("marking a context that carries no guard does nothing and does not throw")
    void noGuardNoEffect() {
        OutsideContentGuard.markRead(null);
        OutsideContentGuard.markRead(new ToolContext(Map.of()));

        assertThat(OutsideContentGuard.of(new ToolContext(Map.of(OutsideContentGuard.KEY, "not a guard")))).isNull();
    }

    @Test
    @DisplayName("the refused tool never runs: the callback answers for it and reports a failed chip")
    void theCallbackRefusesWithoutRunningTheTool() {
        ToolCallback deleteHabit = tool("deleteHabit");
        OutsideContentGuard guard = new OutsideContentGuard();
        List<AgentEvent> events = new CopyOnWriteArrayList<>();
        Map<String, Object> context = new HashMap<>();
        context.put(OutsideContentGuard.KEY, guard);
        context.put(MeteredToolCallback.EVENTS_KEY, (java.util.function.Consumer<AgentEvent>) events::add);
        ToolContext toolContext = new ToolContext(context);
        OutsideContentGuard.markRead(toolContext);

        String answer = new MeteredToolCallback(deleteHabit, new SimpleMeterRegistry()).call("{\"id\":\"x\"}", toolContext);

        assertThat(answer).isEqualTo(OutsideContentGuard.REFUSAL);
        assertThat(events).hasSize(2);
        assertThat(events.get(1).data()).containsEntry("error", OutsideContentGuard.REFUSED_ERROR);
        verify(deleteHabit, never()).call(anyString(), any());
        verify(deleteHabit, never()).call(anyString());
    }

    @Test
    @DisplayName("an allowed tool still runs after outside content was read")
    void theCallbackLetsAnAllowedToolThrough() {
        ToolCallback getHabits = tool("getUserHabits");
        when(getHabits.call(anyString(), any())).thenReturn("{\"habits\":[]}");
        OutsideContentGuard guard = new OutsideContentGuard();
        ToolContext toolContext = new ToolContext(Map.of(OutsideContentGuard.KEY, guard));
        OutsideContentGuard.markRead(toolContext);

        String answer = new MeteredToolCallback(getHabits, new SimpleMeterRegistry()).call("{}", toolContext);

        assertThat(answer).isEqualTo("{\"habits\":[]}");
    }

    private static ToolCallback tool(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn(name);
        when(callback.getToolDefinition()).thenReturn(definition);
        return callback;
    }
}
