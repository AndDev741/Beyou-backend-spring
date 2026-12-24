package beyou.beyouapp.backend.integration.connections;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.ACT;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.OFF;
import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import beyou.beyouapp.backend.domain.connections.pass.AgentPassAi.Payload;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserExportService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The routes both clients were built against, end to end over the test database and the
 * in-memory Google: paths, status codes, error keys and the JSON a card is drawn from.
 */
class AssistantHttpIT extends ConnectionsITBase {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private UserExportService exportService;

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private static String body(String json) {
        return json.replace('\'', '"');
    }

    /** Connects over HTTP the way the web app does, and returns the page's state afterwards. */
    private JsonNode connectOverHttp(String calendar, String gmail) throws Exception {
        JsonNode started = json(mockMvc.perform(post("/connections/google/start")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'calendar':'%s','gmail':'%s','client':'WEB'}".formatted(calendar, gmail))))
                .andExpect(status().isOk()).andReturn());
        String authUrl = started.path("authUrl").asString();
        return json(mockMvc.perform(post("/connections/google/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'%s','state':'%s'}".formatted(param(authUrl, "code"), param(authUrl, "state")))))
                .andExpect(status().isOk()).andReturn());
    }

    // ---- connections ----

    @Test
    @DisplayName("GET /connections before and after connecting, in the shape the page reads")
    void connectionsShape() throws Exception {
        mockMvc.perform(get("/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.google.connected").value(false))
                .andExpect(jsonPath("$.google.account").value(nullValue()))
                .andExpect(jsonPath("$.google.sources", hasSize(2)))
                .andExpect(jsonPath("$.google.sources[0].source").value("GOOGLE_CALENDAR"))
                .andExpect(jsonPath("$.google.sources[0].level").value("OFF"))
                .andExpect(jsonPath("$.google.sources[1].source").value("GMAIL"));

        JsonNode connected = connectOverHttp("READ", "ACT");

        assertThat(connected.path("google").path("connected").asBoolean()).isTrue();
        assertThat(connected.path("google").path("account").asString()).isEqualTo("person@example.com");
        assertThat(connected.path("google").path("needsReconnect").asBoolean()).isFalse();
        assertThat(connected.path("google").path("sources").get(0).path("level").asString()).isEqualTo("READ");
        assertThat(connected.path("google").path("sources").get(1).path("granted").toString())
                .isEqualTo("[\"READ\",\"ACT\"]");
    }

    @Test
    @DisplayName("the start route answers a relative address in the test stack, and refuses a request for nothing")
    void start() throws Exception {
        mockMvc.perform(post("/connections/google/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'calendar':'READ','gmail':'OFF','client':'MOBILE'}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authUrl").value(org.hamcrest.Matchers.startsWith("/?code=fake-code.RO&state=gconn.m.")));

        mockMvc.perform(post("/connections/google/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'calendar':'OFF','gmail':'OFF','client':'WEB'}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorKey").value("INVALID_REQUEST"));
        mockMvc.perform(post("/connections/google/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'calendar':'READ','gmail':'OFF'}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/connections/google/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'calendar':'EVERYTHING','gmail':'OFF','client':'WEB'}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("a state from another account is 400 CONNECTION_TICKET_INVALID")
    void completeWithSomebodyElsesState() throws Exception {
        User other = account("en");
        signedInAs(other);
        String authUrl = json(mockMvc.perform(post("/connections/google/start").contentType(MediaType.APPLICATION_JSON)
                .content(body("{'calendar':'READ','gmail':'READ','client':'WEB'}"))).andReturn()).path("authUrl").asString();

        signedInAs(user);
        mockMvc.perform(post("/connections/google/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'%s','state':'%s'}".formatted(param(authUrl, "code"), param(authUrl, "state")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorKey").value("CONNECTION_TICKET_INVALID"));
        mockMvc.perform(post("/connections/google/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'','state':'x'}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("PUT a level: 200 within the grant, 409 CONNECTION_CONSENT_NEEDED above it, 400 for an unknown app")
    void levels() throws Exception {
        connectOverHttp("READ", "OFF");

        mockMvc.perform(put("/connections/google/sources/GOOGLE_CALENDAR").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'OFF'}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.google.sources[0].level").value("OFF"));
        mockMvc.perform(put("/connections/google/sources/GOOGLE_CALENDAR").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'ACT'}")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorKey").value("CONNECTION_CONSENT_NEEDED"));
        mockMvc.perform(put("/connections/google/sources/SPOTIFY").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'READ'}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/connections/google/sources/GMAIL").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("DELETE /connections/google answers the disconnected page")
    void disconnect() throws Exception {
        connectOverHttp("READ", "READ");

        mockMvc.perform(delete("/connections/google"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.google.connected").value(false));
    }

    // ---- approvals ----

    @Test
    @DisplayName("the sample proposals, the cards' JSON, approve and reject, and the outbox that proves it went out")
    void approvalsOverHttp() throws Exception {
        connectOverHttp("ACT", "ACT");
        String tag = UUID.randomUUID().toString().substring(0, 8);

        JsonNode queued = json(mockMvc.perform(post("/e2e/assistant/sample-approvals")
                        .contentType(MediaType.APPLICATION_JSON).content(body("{'tag':'%s'}".formatted(tag))))
                .andExpect(status().isOk()).andReturn());
        assertThat(queued.path("pending")).hasSize(3);
        JsonNode event = queued.path("pending").get(0);
        JsonNode mail = queued.path("pending").get(1);
        JsonNode task = queued.path("pending").get(2);
        assertThat(event.path("kind").asString()).isEqualTo("GOOGLE_CALENDAR_EVENT");
        assertThat(event.path("status").asString()).isEqualTo("PENDING");
        assertThat(event.path("origin").asString()).isEqualTo("CHAT");
        assertThat(event.path("detail").path("start").asString()).isEqualTo("18:00");
        assertThat(event.path("decidedAt").isNull()).isTrue();
        assertThat(mail.path("detail").path("to").get(0).asString()).isEqualTo("ana@example.com");

        mockMvc.perform(get("/agent/home")).andExpect(jsonPath("$.pendingApprovals").value(3));

        mockMvc.perform(post("/agent/approvals/" + event.path("id").asString() + "/approve"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.link").value(org.hamcrest.Matchers.startsWith("https://calendar.google.com/")));
        mockMvc.perform(post("/agent/approvals/" + mail.path("id").asString() + "/approve"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"));
        mockMvc.perform(post("/agent/approvals/" + task.path("id").asString() + "/reject"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));

        mockMvc.perform(post("/agent/approvals/" + event.path("id").asString() + "/approve"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorKey").value("APPROVAL_CLOSED"));
        mockMvc.perform(post("/agent/approvals/" + UUID.randomUUID() + "/approve"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorKey").value("APPROVAL_NOT_FOUND"));

        mockMvc.perform(get("/agent/approvals"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending", hasSize(0)))
                .andExpect(jsonPath("$.recent", hasSize(3)));

        JsonNode outbox = json(mockMvc.perform(get("/e2e/assistant/google-outbox")).andReturn());
        assertThat(outbox.path("events").toString()).contains("Dentist " + tag);
        assertThat(outbox.path("mail").toString()).contains("Thursday call " + tag);
    }

    @Test
    @DisplayName("approving with nothing connected is 200 with the card still PENDING and the reason on it")
    void approveBeforeConnecting() throws Exception {
        JsonNode queued = json(mockMvc.perform(post("/e2e/assistant/sample-approvals")
                .contentType(MediaType.APPLICATION_JSON).content(body("{'tag':'held'}"))).andReturn());

        mockMvc.perform(post("/agent/approvals/" + queued.path("pending").get(0).path("id").asString() + "/approve"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.errorKey").value("CONNECTION_NOT_CONNECTED"));
    }

    // ---- the assistant's own check ----

    @Test
    @DisplayName("the switch, run now, and marking the note as seen")
    void theOwnCheck() throws Exception {
        mockMvc.perform(put("/agent/proactive").contentType(MediaType.APPLICATION_JSON).content(body("{'enabled':true}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorKey").value("CONNECTION_NOT_CONNECTED"));
        mockMvc.perform(post("/agent/proactive/run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.home.proactive.available").value(false));

        connectOverHttp("READ", "READ");
        mockMvc.perform(put("/agent/proactive").contentType(MediaType.APPLICATION_JSON).content(body("{'enabled':true}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proactive.enabled").value(true));
        mockMvc.perform(put("/agent/proactive").contentType(MediaType.APPLICATION_JSON).content(body("{}")))
                .andExpect(status().isBadRequest());

        when(passAi.decide(any(), anyString())).thenReturn(new Payload(false, "Ana asked to move the call.", List.of()));
        mockMvc.perform(post("/agent/proactive/run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("POSTED"))
                .andExpect(jsonPath("$.home.proactive.unread").value(true))
                .andExpect(jsonPath("$.home.proactive.updatesChatId").isNotEmpty());

        mockMvc.perform(post("/agent/home/seen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proactive.unread").value(false));
    }

    // ---- the data export ----

    @Test
    @DisplayName("the export names the connected account and the proposals, and never the token")
    @SuppressWarnings("unchecked")
    void export() throws Exception {
        connectOverHttp("READ", "ACT");
        mockMvc.perform(post("/e2e/assistant/sample-approvals").contentType(MediaType.APPLICATION_JSON)
                .content(body("{'tag':'export'}"))).andExpect(status().isOk());

        Map<String, Object> export = exportService.exportUserData();

        List<Map<String, Object>> apps = (List<Map<String, Object>>) export.get("connectedApps");
        assertThat(apps).hasSize(1);
        assertThat(apps.get(0)).containsEntry("account", "person@example.com");
        assertThat(apps.get(0).get("gmail").toString()).isEqualTo("ACT");
        assertThat((List<Object>) export.get("assistantProposals")).hasSize(3);
        assertThat((Map<String, Object>) export.get("assistantOwnCheck")).containsEntry("enabled", false);
        String everything = mapper.writeValueAsString(export);
        assertThat(everything).doesNotContain("fake-refresh", "v1:");
    }
}
