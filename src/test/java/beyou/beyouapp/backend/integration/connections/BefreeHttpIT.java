package beyou.beyouapp.backend.integration.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserExportService;
import beyou.beyouapp.backend.user.enums.UserRole;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The beFree routes as the web app calls them, over the test database and the in-memory
 * beFree: paths, status codes, error keys and the JSON the Connected apps block and an
 * approval card are drawn from.
 */
class BefreeHttpIT extends ConnectionsITBase {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private UserExportService exportService;

    private User admin;

    @BeforeEach
    void anAdministrator() {
        admin = account("en");
        admin.setUserRole(UserRole.ADMIN);
        admin = userRepository.saveAndFlush(admin);
        signedInAs(admin);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private static String body(String json) {
        return json.replace('\'', '"');
    }

    /** The trip as the web app makes it: start, the consent address, the code and state posted back. */
    private JsonNode connectOverHttp(String level) throws Exception {
        String authUrl = json(mockMvc.perform(post("/connections/befree/start")
                        .contentType(MediaType.APPLICATION_JSON).content(body("{'level':'%s'}".formatted(level))))
                .andExpect(status().isOk()).andReturn()).path("authUrl").asString();
        return json(mockMvc.perform(post("/connections/befree/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'%s','state':'%s'}".formatted(param(authUrl, "code"), param(authUrl, "state")))))
                .andExpect(status().isOk()).andReturn());
    }

    // ---- who sees it ----

    @Test
    @DisplayName("an ordinary account's page carries no beFree, and every beFree route answers CONNECTION_UNAVAILABLE")
    void anOrdinaryAccount() throws Exception {
        signedInAs(user);

        mockMvc.perform(get("/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.google.connected").value(false))
                .andExpect(jsonPath("$.befree").doesNotExist());

        mockMvc.perform(post("/connections/befree/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'READ'}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("CONNECTION_UNAVAILABLE"));
        mockMvc.perform(post("/connections/befree/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'fake-befree-code.r.x.y','state':'bfconn.w.x'}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("CONNECTION_UNAVAILABLE"));
        mockMvc.perform(put("/connections/befree/level").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'READ'}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("CONNECTION_UNAVAILABLE"));
        mockMvc.perform(delete("/connections/befree"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("CONNECTION_UNAVAILABLE"));
        mockMvc.perform(post("/e2e/assistant/befree-sample-approval").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'tag':'nobody'}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("CONNECTION_NOT_CONNECTED"));
        assertThat(count("befree_connections", user)).isZero();
    }

    // ---- the page ----

    @Test
    @DisplayName("GET /connections for an administrator, before and after connecting, in the shape the page reads")
    void connectionsShape() throws Exception {
        mockMvc.perform(get("/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.google.sources", hasSize(2)))
                .andExpect(jsonPath("$.befree.connected").value(false))
                .andExpect(jsonPath("$.befree.needsReconnect").value(false))
                .andExpect(jsonPath("$.befree.level").value("OFF"))
                .andExpect(jsonPath("$.befree.granted", hasSize(0)))
                .andExpect(jsonPath("$.befree.connectedAt").doesNotExist());

        JsonNode connected = connectOverHttp("ACT");

        assertThat(connected.path("google").path("connected").asBoolean()).as("Google is untouched").isFalse();
        assertThat(connected.path("befree").path("connected").asBoolean()).isTrue();
        assertThat(connected.path("befree").path("level").asString()).isEqualTo("ACT");
        assertThat(connected.path("befree").path("granted").toString()).isEqualTo("[\"READ\",\"ACT\"]");
        assertThat(connected.path("befree").path("connectedAt").asString()).isNotBlank();

        mockMvc.perform(get("/connections")).andExpect(jsonPath("$.befree.connected").value(true));
    }

    @Test
    @DisplayName("the Google routes answer the beFree block too, so the page never loses it between two calls")
    void theGoogleRoutesCarryBefree() throws Exception {
        connectOverHttp("READ");

        JsonNode started = json(mockMvc.perform(post("/connections/google/start").contentType(MediaType.APPLICATION_JSON)
                .content(body("{'calendar':'READ','gmail':'OFF','client':'WEB'}"))).andExpect(status().isOk()).andReturn());
        String authUrl = started.path("authUrl").asString();
        mockMvc.perform(post("/connections/google/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'%s','state':'%s'}".formatted(param(authUrl, "code"), param(authUrl, "state")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.google.connected").value(true))
                .andExpect(jsonPath("$.befree.connected").value(true));
        mockMvc.perform(put("/connections/google/sources/GOOGLE_CALENDAR").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'OFF'}")))
                .andExpect(jsonPath("$.befree.level").value("READ"));
        mockMvc.perform(delete("/connections/google"))
                .andExpect(jsonPath("$.google.connected").value(false))
                .andExpect(jsonPath("$.befree.connected").value(true));
    }

    // ---- the trip ----

    @Test
    @DisplayName("the start route answers a relative address in the test stack, and refuses a request for nothing")
    void start() throws Exception {
        mockMvc.perform(post("/connections/befree/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'READ'}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authUrl").value(startsWith("/?code=fake-befree-code.r.client_fake")))
                .andExpect(jsonPath("$.authUrl").value(org.hamcrest.Matchers.containsString("&state=bfconn.w.")));

        mockMvc.perform(post("/connections/befree/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'OFF'}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("INVALID_REQUEST"));
        mockMvc.perform(post("/connections/befree/start").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/connections/befree/start").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'EVERYTHING'}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("a state from another administrator is 400 CONNECTION_TICKET_INVALID, and an empty code is 400")
    void completeWithSomebodyElsesState() throws Exception {
        User other = account("en");
        other.setUserRole(UserRole.ADMIN);
        other = userRepository.saveAndFlush(other);
        signedInAs(other);
        String authUrl = json(mockMvc.perform(post("/connections/befree/start").contentType(MediaType.APPLICATION_JSON)
                .content(body("{'level':'READ'}"))).andReturn()).path("authUrl").asString();

        signedInAs(admin);
        mockMvc.perform(post("/connections/befree/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'%s','state':'%s'}".formatted(param(authUrl, "code"), param(authUrl, "state")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorKey").value("CONNECTION_TICKET_INVALID"));
        mockMvc.perform(post("/connections/befree/complete").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'code':'','state':'x'}")))
                .andExpect(status().isBadRequest());
    }

    // ---- levels and the way out ----

    @Test
    @DisplayName("PUT the level: 200 within what beFree allowed, 409 CONNECTION_CONSENT_NEEDED above it, 400 with nothing connected")
    void levels() throws Exception {
        mockMvc.perform(put("/connections/befree/level").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'READ'}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorKey").value("CONNECTION_NOT_CONNECTED"));

        connectOverHttp("READ");

        mockMvc.perform(put("/connections/befree/level").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'OFF'}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.befree.level").value("OFF"))
                .andExpect(jsonPath("$.befree.connected").value(true));
        mockMvc.perform(put("/connections/befree/level").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'level':'ACT'}")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorKey").value("CONNECTION_CONSENT_NEEDED"));
        mockMvc.perform(put("/connections/befree/level").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("DELETE /connections/befree answers the page with beFree offered again")
    void disconnect() throws Exception {
        connectOverHttp("ACT");

        mockMvc.perform(delete("/connections/befree"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.befree.connected").value(false))
                .andExpect(jsonPath("$.befree.level").value("OFF"));
        assertThat(count("befree_connections", admin)).isZero();
    }

    // ---- a proposed change, end to end ----

    @Test
    @DisplayName("the sample proposal, the card's JSON, Approve, and the fake ledger that proves the change was made")
    void aChangeOverHttp() throws Exception {
        connectOverHttp("ACT");
        String tag = UUID.randomUUID().toString().substring(0, 8);

        JsonNode queued = json(mockMvc.perform(post("/e2e/assistant/befree-sample-approval")
                        .contentType(MediaType.APPLICATION_JSON).content(body("{'tag':'%s'}".formatted(tag))))
                .andExpect(status().isOk()).andReturn());

        assertThat(queued.path("pending")).hasSize(1);
        JsonNode card = queued.path("pending").get(0);
        assertThat(card.path("kind").asString()).isEqualTo("BEFREE_ACTION");
        assertThat(card.path("status").asString()).isEqualTo("PENDING");
        assertThat(card.path("title").asString()).isEqualTo("Record lunch " + tag + ": 12.50 EUR");
        assertThat(card.path("reason").asString()).isEqualTo("You said you paid for lunch today");
        assertThat(card.path("detail").path("tool").asString()).isEqualTo("add_transaction");
        assertThat(card.path("detail").path("toolTitle").asString()).isEqualTo("Add a transaction");
        assertThat(card.path("detail").path("arguments").path("amount").asDouble()).isEqualTo(-12.5);
        assertThat(card.path("detail").path("arguments").path("description").asString()).isEqualTo("Lunch " + tag);
        assertThat(json(mockMvc.perform(get("/e2e/assistant/befree-ledger")).andReturn()).toString())
                .as("nothing reaches the ledger before a yes").doesNotContain("Lunch " + tag);
        mockMvc.perform(get("/agent/home")).andExpect(jsonPath("$.pendingApprovals").value(1));

        mockMvc.perform(post("/agent/approvals/" + card.path("id").asString() + "/approve"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.link").doesNotExist());

        JsonNode ledger = json(mockMvc.perform(get("/e2e/assistant/befree-ledger")).andExpect(status().isOk()).andReturn());
        assertThat(ledger.toString()).contains("\"tool\":\"add_transaction\"", "Lunch " + tag);
        mockMvc.perform(post("/agent/approvals/" + card.path("id").asString() + "/approve"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorKey").value("APPROVAL_CLOSED"));
    }

    @Test
    @DisplayName("the sample route refuses below read and act, and a tag that is not a plain word")
    void theSampleRouteKeepsTheRules() throws Exception {
        connectOverHttp("READ");

        mockMvc.perform(post("/e2e/assistant/befree-sample-approval").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'tag':'reader'}")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorKey").value("CONNECTION_CONSENT_NEEDED"));
        mockMvc.perform(post("/e2e/assistant/befree-sample-approval").contentType(MediaType.APPLICATION_JSON)
                        .content(body("{'tag':'<script>'}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/agent/approvals")).andExpect(jsonPath("$.pending", hasSize(0)));
    }

    // ---- the data export ----

    @Test
    @DisplayName("the export lists beFree beside Google with how far it goes, and never the token")
    @SuppressWarnings("unchecked")
    void export() throws Exception {
        connectOverHttp("ACT");
        mockMvc.perform(post("/e2e/assistant/befree-sample-approval").contentType(MediaType.APPLICATION_JSON)
                .content(body("{'tag':'export'}"))).andExpect(status().isOk());

        Map<String, Object> export = exportService.exportUserData();

        List<Map<String, Object>> apps = (List<Map<String, Object>>) export.get("connectedApps");
        assertThat(apps).hasSize(1);
        assertThat(apps.get(0)).containsEntry("provider", "BEFREE").containsEntry("mayChangeTheLedger", true);
        assertThat(apps.get(0).get("level").toString()).isEqualTo("ACT");
        assertThat((List<Object>) export.get("assistantProposals")).hasSize(1);
        String everything = mapper.writeValueAsString(export);
        assertThat(everything).contains("Record lunch export").doesNotContain("fake-befree-refresh", "v1:");
    }
}
