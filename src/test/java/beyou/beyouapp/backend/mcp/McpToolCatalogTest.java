package beyou.beyouapp.backend.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;

import beyou.beyouapp.backend.domain.aiAgent.BefreeTools;
import beyou.beyouapp.backend.domain.aiAgent.ConnectionTools;
import beyou.beyouapp.backend.domain.aiAgent.NotionTools;
import beyou.beyouapp.backend.domain.aiAgent.Tools;

/**
 * An outside agent has the assistant's tools. A tool added to the assistant reaches it on its own,
 * and this makes whoever adds one say what it does first: left out of the sets it would be shown
 * to the person as something that can delete, and hidden from a connection that may only read.
 */
class McpToolCatalogTest {

    private static final List<Set<String>> SETS = List.of(McpToolCatalog.READS, McpToolCatalog.ADDS,
            McpToolCatalog.CHANGES, McpToolCatalog.CHAT_ONLY);

    @Test
    @DisplayName("every tool of the assistant is in exactly one of the sets in McpToolCatalog")
    void everyToolIsSorted() {
        Set<String> sorted = new HashSet<>();
        for (Set<String> set : SETS) {
            for (String name : set) {
                assertThat(sorted.add(name)).as(name + " is in two sets").isTrue();
            }
        }
        assertThat(sorted).containsExactlyInAnyOrderElementsOf(assistantTools());
    }

    @Test
    void aTitleReadsAsWords() {
        assertThat(McpToolCatalog.title("createUserHabit")).isEqualTo("Create user habit");
    }

    /** All the assistant can be handed, and the one tool written for outside agents. */
    static List<String> assistantTools() {
        return Stream.of(McpContextTool.class, Tools.class, ConnectionTools.class, BefreeTools.class, NotionTools.class)
                .flatMap(type -> Arrays.stream(type.getDeclaredMethods()))
                .filter(method -> method.isAnnotationPresent(Tool.class))
                .map(java.lang.reflect.Method::getName)
                .toList();
    }
}
