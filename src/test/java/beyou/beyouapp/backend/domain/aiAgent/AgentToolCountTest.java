package beyou.beyouapp.backend.domain.aiAgent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;

/**
 * The number of tools the assistant has is written down in one place, the javadoc of
 * {@code AiAgentService.agentClient}, where it explains why {@code tool_choice: required} is
 * off by default. Adding a tool without correcting it leaves a number nobody trusts, and it
 * has been wrong before. This reads the number out of the source and counts the methods.
 *
 * <p>The tools live on two beans, both handed to {@code ToolCallbacks.from}: {@link Tools}
 * (everything inside Beyou) and {@link ConnectionTools} (Google Calendar, Gmail and the
 * approvals queue). The count is the two together.
 */
class AgentToolCountTest {

    private static final Path SERVICE_SOURCE =
            Path.of("src/main/java/beyou/beyouapp/backend/domain/aiAgent/AiAgentService.java");
    private static final Pattern WRITTEN = Pattern.compile("With (\\d+) registered tools");

    @Test
    @DisplayName("the tool count written in AiAgentService is the number of @Tool methods on the two tool beans")
    void theWrittenCountIsTheRealOne() throws IOException {
        long registered = toolNames().size();
        Matcher written = WRITTEN.matcher(Files.readString(SERVICE_SOURCE, StandardCharsets.UTF_8));

        assertThat(written.find()).as("the sentence that states the count is still in the javadoc").isTrue();
        assertThat(written.group(1))
                .as("correct the number in the AiAgentService.agentClient javadoc")
                .isEqualTo(String.valueOf(registered));
    }

    /** A tool with the same name twice would be registered once, and the count would lie. */
    @Test
    void everyToolHasItsOwnName() {
        assertThat(toolNames()).doesNotHaveDuplicates();
    }

    /** The name of every tool the model is given, across the two beans. */
    static List<String> toolNames() {
        return Stream.of(Tools.class, ConnectionTools.class)
                .flatMap(type -> Arrays.stream(type.getDeclaredMethods()))
                .filter(method -> method.isAnnotationPresent(Tool.class))
                .map(method -> method.getName())
                .toList();
    }
}
