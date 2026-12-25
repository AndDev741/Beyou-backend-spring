package beyou.beyouapp.backend.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import beyou.beyouapp.backend.domain.connections.ConnectionClient;
import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.user.User;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** What an agent that got in can say, and what it is answered. */
class McpServerIT extends McpITBase {

    private static final String VERSION = "2026-07-28";

    private static final Path TOOLS_FILE = Path.of("mcp-tools.json");

    @Autowired GoogleConnectionService google;
    @Autowired McpToolCatalog catalog;

    // ---- the tools ----

    @Test
    @DisplayName("mcp-tools.json lists every tool the way the server describes it, for the server's API map to read")
    void theCommittedToolListIsTheOneTheCodeProduces() throws Exception {
        String generated = JsonMapper.builder()
                .enable(SerializationFeature.INDENT_OUTPUT, SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build()
                .writeValueAsString(catalog.entries().stream().map(McpServer::describe).toList()) + "\n";
        if (Boolean.getBoolean("openapi.write")) {
            Files.writeString(TOOLS_FILE, generated);
        }
        assertThat(Files.readString(TOOLS_FILE))
                .as("mcp-tools.json is stale. Run: ./mvnw test -Dtest=McpServerIT -Dopenapi.write=true")
                .isEqualTo(generated);
    }

    @Test
    @DisplayName("an agent allowed everything is offered every tool the assistant has, minus the two that draw in its chat")
    void theSameToolsAsTheAssistant() throws Exception {
        List<String> offered = toolNames(agentToken(user, true, true));

        Set<String> expected = new HashSet<>(McpToolCatalogTest.assistantTools());
        expected.removeAll(McpToolCatalog.CHAT_ONLY);
        expected.removeIf(name -> name.contains("Befree") || name.contains("Notion")); // not connected
        assertThat(offered).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(offered.getFirst()).isEqualTo("getBeyouContext");
    }

    @Test
    void aToolIsDescribedWithItsSchemaAndWhatItCanDo() throws Exception {
        JsonNode tools = request(agentToken(user, true, true), "tools/list", Map.of()).path("result").path("tools");
        for (JsonNode tool : tools) {
            assertThat(tool.path("description").asString()).as(tool.path("name").asString()).isNotBlank();
            assertThat(tool.path("inputSchema").path("type").asString()).isEqualTo("object");
            if (tool.path("name").asString().equals("deleteUserHabit")) {
                assertThat(tool.path("title").asString()).isEqualTo("Delete user habit");
                assertThat(tool.path("annotations").path("destructiveHint").asBoolean()).isTrue();
                assertThat(tool.path("annotations").path("readOnlyHint").asBoolean()).isFalse();
                assertThat(tool.path("annotations").path("openWorldHint").asBoolean()).isFalse();
            }
        }
    }

    @Test
    void anAgentWorksOnTheAccountThatLetItIn() throws Exception {
        String token = agentToken(user, true, false);
        JsonNode context = json.readTree(textOf(call(token, "getBeyouContext", Map.of())));
        assertThat(context.path("timezone").asString()).isEqualTo("America/Sao_Paulo");
        assertThat(context.path("iconIds").asString()).isNotBlank();

        JsonNode created = call(token, "createUserCategory", category("Health"));
        assertThat(created.path("isError").asBoolean()).as(textOf(created)).isFalse();
        assertThat(textOf(call(token, "getUserCategories", Map.of()))).contains("Health");

        User other = account();
        assertThat(textOf(call(agentToken(other, false, false), "getUserCategories", Map.of()))).doesNotContain("Health");
    }

    @Test
    @DisplayName("a connection that may only read is offered nothing else, and cannot call it either")
    void readOnly() throws Exception {
        String token = agentToken(user, false, false);
        assertThat(McpToolCatalog.READS).containsAll(toolNames(token));

        JsonNode refused = call(token, "createUserCategory", category("Sneaked in"));
        assertThat(refused.path("isError").asBoolean()).isTrue();
        assertThat(textOf(refused)).contains("may only read");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM categories WHERE user_id = ?", Long.class, user.getId()))
                .isZero();
    }

    @Test
    void theOtherAppsNeedTheirOwnYes() throws Exception {
        String token = agentToken(user, true, false);
        assertThat(toolNames(token)).contains("createUserHabit")
                .doesNotContain("searchGmail", "getGoogleCalendar", "queueEmail", "getPendingApprovals");
        JsonNode refused = call(token, "searchGmail", Map.of("query", "from:bank"));
        assertThat(refused.path("isError").asBoolean()).isTrue();
        assertThat(textOf(refused)).contains("did not let this connection reach");
    }

    @Test
    @DisplayName("after it read mail, a connection cannot edit or delete for a while")
    void outsideContentHoldsTheConnection() throws Exception {
        String authUrl = google.start(user, ConnectionLevel.READ, ConnectionLevel.READ, ConnectionClient.WEB);
        google.complete(user, query(authUrl).get("code"), query(authUrl).get("state"));
        String token = agentToken(user, true, true);
        call(token, "createUserCategory", category("Health"));
        String id = jdbc.queryForObject("SELECT id FROM categories WHERE user_id = ?", String.class, user.getId());

        JsonNode mail = call(token, "searchGmail", Map.of("query", "in:inbox"));
        assertThat(mail.path("isError").asBoolean()).as(textOf(mail)).isFalse();
        JsonNode held = call(token, "deleteUserCategory", Map.of("categoryId", id));
        assertThat(held.path("isError").asBoolean()).isTrue();
        assertThat(textOf(held)).startsWith("Held back");
        assertThat(textOf(call(token, "getUserCategories", Map.of()))).contains("Health");

        // The hold is on the connection that read, and another one of the same person goes on.
        String another = agentToken(user, true, false);
        assertThat(call(another, "getUserCategories", Map.of()).path("isError").asBoolean()).isFalse();
        assertThat(textOf(call(another, "deleteUserCategory", Map.of("categoryId", id)))).doesNotContain("Held back");
    }

    @Test
    void aCallThatFailsIsAnAnswerTheAgentCanRead() throws Exception {
        String token = agentToken(user, true, false);
        JsonNode missing = call(token, "deleteUserCategory",
                Map.of("categoryId", "00000000-0000-0000-0000-000000000000"));
        assertThat(textOf(missing)).isNotBlank().doesNotContain("Exception", "org.hibernate", "beyou.beyouapp");
        JsonNode nonsense = call(token, "deleteUserCategory", Map.of("categoryId", "not-an-id"));
        assertThat(nonsense.path("isError").asBoolean()).isTrue();
        assertThat(textOf(nonsense)).doesNotContain("beyou.beyouapp");

        send(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"showDiagram\"}}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32602));
    }

    private static Map<String, Object> category(String name) {
        return Map.of("category",
                Map.of("name", name, "description", "", "icon", "MdFavorite", "experience", "BEGINNER"));
    }

    // ---- the protocol until 2025-11-25 ----

    @Test
    void theHandshake() throws Exception {
        String token = agentToken(user, true, false);
        JsonNode known = request(token, "initialize", Map.of("protocolVersion", "2025-06-18",
                "capabilities", Map.of(), "clientInfo", Map.of("name", "t", "version", "1"))).path("result");
        assertThat(known.path("protocolVersion").asString()).isEqualTo("2025-06-18");
        assertThat(known.path("serverInfo").path("name").asString()).isEqualTo("beyou");
        assertThat(known.path("capabilities").has("tools")).isTrue();
        assertThat(known.path("instructions").asString()).contains("getBeyouContext");

        JsonNode unknown = request(token, "initialize", Map.of("protocolVersion", "1999-01-01")).path("result");
        assertThat(unknown.path("protocolVersion").asString()).isEqualTo("2025-11-25");

        send(token, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").andExpect(status().isAccepted())
                .andExpect(header().doesNotExist("Mcp-Session-Id"));
        assertThat(request(token, "ping", Map.of()).path("result").isObject()).isTrue();
        assertThat(request(token, "resources/list", Map.of()).path("error").path("code").asInt()).isEqualTo(-32601);
    }

    @Test
    void whatIsNotOneMessageIsRefused() throws Exception {
        String token = agentToken(user, true, false);
        send(token, "{not json").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32700));
        send(token, "[]").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32600));
        send(token, "{\"id\":1,\"method\":\"ping\"}").andExpect(status().isBadRequest());
        send(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}").andExpect(status().isAccepted());
        mvc.perform(get("/mcp").header("Authorization", "Bearer " + token))
                .andExpect(status().isMethodNotAllowed()).andExpect(header().string("Allow", "POST"));
        mvc.perform(delete("/mcp").header("Authorization", "Bearer " + token)).andExpect(status().isMethodNotAllowed());
    }

    // ---- the protocol since 2026-07-28 ----

    @Nested
    class WithoutAHandshake {

        private String token;

        @BeforeEach
        void in() throws Exception {
            token = agentToken(user, true, false);
        }

        @Test
        void discover() throws Exception {
            modern("server/discover", null, VERSION, VERSION, "server/discover", null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.supportedVersions[0]").value(VERSION))
                    .andExpect(jsonPath("$.result.capabilities.tools").exists())
                    .andExpect(jsonPath("$.result.resultType").value("complete"))
                    .andExpect(jsonPath("$.result.cacheScope").value("private"))
                    .andExpect(jsonPath("$.result._meta['io.modelcontextprotocol/serverInfo'].name").value("beyou"));
        }

        @Test
        void listAndCall() throws Exception {
            modern("tools/list", null, VERSION, VERSION, "tools/list", null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.tools[0].name").value("getBeyouContext"))
                    .andExpect(jsonPath("$.result.ttlMs").isNumber());
            modern("tools/call", "getUserHabits", VERSION, VERSION, "tools/call", "getUserHabits")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.isError").value(false))
                    .andExpect(jsonPath("$.result.resultType").value("complete"));
            modern("tools/call", "getUserHabits", VERSION, VERSION, "tools/call", "=?base64?Z2V0VXNlckhhYml0cw==?=")
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("headers that disagree with the body are refused before anything runs")
        void mismatch() throws Exception {
            modern("tools/list", null, VERSION, null, "tools/list", null)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32020));
            modern("tools/list", null, VERSION, VERSION, "tools/call", null)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32020));
            modern("tools/call", "getUserHabits", VERSION, VERSION, "tools/call", "getUserTasks")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32020));
        }

        @Test
        void aVersionFromTheFutureIsToldWhatThereIs() throws Exception {
            modern("tools/list", null, "2031-01-01", "2031-01-01", "tools/list", null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value(-32022))
                    .andExpect(jsonPath("$.error.data.supported[0]").value(VERSION))
                    .andExpect(jsonPath("$.error.data.requested").value("2031-01-01"));
            modern("resources/list", null, VERSION, VERSION, "resources/list", null)
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value(-32601));
        }

        private ResultActions modern(String method, String tool, String inBody, String inHeader, String methodHeader,
                String nameHeader) throws Exception {
            var params = new java.util.HashMap<String, Object>(
                    Map.of("_meta", Map.of("io.modelcontextprotocol/protocolVersion", inBody)));
            if (tool != null) {
                params.put("name", tool);
                params.put("arguments", Map.of());
            }
            var request = post("/mcp").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).header("Mcp-Method", methodHeader)
                    .content(json.writeValueAsString(
                            Map.of("jsonrpc", "2.0", "id", "a", "method", method, "params", params)));
            if (inHeader != null) {
                request.header("MCP-Protocol-Version", inHeader);
            }
            if (nameHeader != null) {
                request.header("Mcp-Name", nameHeader);
            }
            return mvc.perform(request);
        }
    }
}
