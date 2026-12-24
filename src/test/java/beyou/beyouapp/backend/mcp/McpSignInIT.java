package beyou.beyouapp.backend.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import beyou.beyouapp.backend.mcp.oauth.McpOAuthService;
import beyou.beyouapp.backend.user.User;
import tools.jackson.databind.JsonNode;

/** How an outside agent gets in, how it is kept out, and how it is shown the door. */
class McpSignInIT extends McpITBase {

    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

    @Autowired McpOAuthService oauth;

    // ---- the door ----

    @Test
    @DisplayName("without a token the answer is a 401 that says where to get one")
    void withoutAToken() throws Exception {
        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content(PING))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate",
                        containsString("resource_metadata=\"http://localhost/.well-known/oauth-protected-resource/")))
                .andExpect(header().string("WWW-Authenticate", not(containsString("invalid_token"))));
        send("bya_made-up", PING).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("error=\"invalid_token\"")));
    }

    @Test
    @DisplayName("a session's JWT opens nothing here, and an agent's token opens nothing else")
    void theTwoCredentialsNeverCross() throws Exception {
        String token = agentToken(user, true, true);
        send(token, PING).andExpect(status().isOk());
        send(sessions.generateJwtToken(user), PING).andExpect(status().isUnauthorized());

        for (String route : List.of("/habit", "/connections/agents", "/user/export")) {
            int answer = mvc.perform(get(route).header("Authorization", "Bearer " + token))
                    .andReturn().getResponse().getStatus();
            assertThat(answer).as(route).isIn(401, 403);
        }
        String client = register(CALLBACK);
        int consent = mvc.perform(asking(post("/connections/agents/authorize"), client, CALLBACK)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"approve\":true,\"write\":true,\"outsideApps\":true}")).andReturn().getResponse().getStatus();
        assertThat(consent).as("an agent letting itself in with more").isIn(401, 403);
    }

    @Test
    @DisplayName("a browser on any origin may call it, and never with credentials of its own")
    void corsForAgents() throws Exception {
        for (String path : List.of("/mcp", "/oauth/register", "/oauth/token", "/oauth/revoke")) {
            mvc.perform(options(path).header("Origin", "https://inspector.example")
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "authorization,mcp-protocol-version"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Origin", "*"))
                    .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        }
    }

    // ---- registering ----

    @Test
    void anAppOutsideTheListCannotRegister() throws Exception {
        mvc.perform(post("/oauth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"client_name\":\"Claude\",\"redirect_uris\":[\"https://evil.example/cb\"]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_redirect_uri"));
        mvc.perform(post("/oauth/register").contentType(MediaType.APPLICATION_JSON).content("nonsense"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_client_metadata"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_clients", Long.class)).isZero();
    }

    // ---- consent ----

    @Test
    void theConsentPageIsToldWhoAsksAndWhereItGoes() throws Exception {
        String client = register(CALLBACK);
        mvc.perform(asking(get("/connections/agents/authorize"), client, CALLBACK).header("Authorization", session(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app").value("Claude"))
                .andExpect(jsonPath("$.returnsTo").value("claude.ai"))
                .andExpect(jsonPath("$.local").value(false))
                .andExpect(jsonPath("$.outsideApps").isEmpty());
    }

    @Test
    void aRequestThatDoesNotHoldUpIsNeverRedirected() throws Exception {
        String client = register(CALLBACK);
        // Allowed on this server, and still not the address this app registered.
        mvc.perform(asking(get("/connections/agents/authorize"), client, "http://localhost:1/cb")
                .header("Authorization", session(user)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_redirect_uri"));
        mvc.perform(asking(get("/connections/agents/authorize"), "beyou_nobody", CALLBACK)
                .header("Authorization", session(user)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_client"));
        mvc.perform(get("/connections/agents/authorize").queryParam("client_id", client)
                .queryParam("redirect_uri", CALLBACK).queryParam("response_type", "code")
                .header("Authorization", session(user)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_request"));
    }

    @Test
    void sayingNoTellsTheAppAndLetsNobodyIn() throws Exception {
        String to = json(decide(user, register(CALLBACK), "{\"approve\":false}").andExpect(status().isOk()))
                .path("redirect").asString();

        assertThat(to).startsWith(CALLBACK + "?");
        assertThat(query(to)).containsEntry("error", "access_denied").containsEntry("state", "st&te")
                .containsEntry("iss", "http://localhost").doesNotContainKey("code");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_grants", Long.class)).isZero();
    }

    // ---- codes and tokens ----

    @Test
    void aCodeWorksOnce() throws Exception {
        String client = register(CALLBACK);
        String code = code(user, client, true, false);
        trade(client, code, VERIFIER).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.expires_in").value(3600))
                .andExpect(jsonPath("$.scope").value("read write"));
        trade(client, code, VERIFIER).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
    }

    @Test
    @DisplayName("a wrong verifier spends the code, so there is no second guess")
    void aWrongVerifierSpendsTheCode() throws Exception {
        String client = register(CALLBACK);
        String code = code(user, client, true, false);
        trade(client, code, "x".repeat(50)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
        trade(client, code, VERIFIER).andExpect(status().isBadRequest());
    }

    @Test
    void aCodeOfOneAppIsWorthNothingToAnother() throws Exception {
        String code = code(user, register(CALLBACK), true, false);
        trade(register(CALLBACK), code, VERIFIER).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
    }

    @Test
    void aCodeRunsOut() throws Exception {
        String client = register(CALLBACK);
        String code = code(user, client, true, false);
        jdbc.update("UPDATE mcp_tokens SET expires_at = now() - interval '1 second'");
        trade(client, code, VERIFIER).andExpect(status().isBadRequest());
    }

    @Test
    void tokensAreOnlyIssuedForThisServer() throws Exception {
        String client = register(CALLBACK);
        String code = code(user, client, true, false);
        mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "authorization_code").param("client_id", client).param("code", code)
                .param("code_verifier", VERIFIER).param("resource", "https://other.example/mcp"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_target"));
    }

    @Test
    void onlyHashesAreStored() throws Exception {
        String client = register(CALLBACK);
        JsonNode tokens = json(trade(client, code(user, client, true, false), VERIFIER));
        List<String> stored = jdbc.queryForList("SELECT token_hash FROM mcp_tokens", String.class);
        assertThat(stored).hasSize(2).allMatch(hash -> hash.matches("[0-9a-f]{64}"))
                .doesNotContain(tokens.path("access_token").asString(), tokens.path("refresh_token").asString());
    }

    @Test
    void anAccessTokenRunsOutAndTheRefreshTokenRenewsIt() throws Exception {
        String client = register(CALLBACK);
        JsonNode first = json(trade(client, code(user, client, true, false), VERIFIER));
        jdbc.update("UPDATE mcp_tokens SET expires_at = now() - interval '1 second' WHERE kind = 'ACCESS'");
        send(first.path("access_token").asString(), PING).andExpect(status().isUnauthorized());

        JsonNode second = json(renew(client, first.path("refresh_token").asString()).andExpect(status().isOk()));
        send(second.path("access_token").asString(), PING).andExpect(status().isOk());
        assertThat(second.path("refresh_token").asString()).isNotEqualTo(first.path("refresh_token").asString());
        // A lost answer: the retired one still works for a minute.
        renew(client, first.path("refresh_token").asString()).andExpect(status().isOk());
    }

    @Test
    @DisplayName("a retired refresh token that turns up after its minute ends the connection")
    void reuseEndsTheConnection() throws Exception {
        String client = register(CALLBACK);
        JsonNode first = json(trade(client, code(user, client, true, false), VERIFIER));
        JsonNode second = json(renew(client, first.path("refresh_token").asString()));
        jdbc.update("UPDATE mcp_tokens SET expires_at = now() - interval '1 second' WHERE superseded");

        renew(client, first.path("refresh_token").asString()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
        send(second.path("access_token").asString(), PING).andExpect(status().isUnauthorized());
        renew(client, second.path("refresh_token").asString()).andExpect(status().isBadRequest());
    }

    @Test
    void anAppCanHandItsTokenBack() throws Exception {
        String token = agentToken(user, true, false);
        mvc.perform(post("/oauth/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", token))
                .andExpect(status().isOk());
        send(token, PING).andExpect(status().isUnauthorized());
        mvc.perform(post("/oauth/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", "none"))
                .andExpect(status().isOk());
    }

    // ---- the person's list ----

    @Test
    void theListShowsAnAgentAndDisconnectingStopsItAtOnce() throws Exception {
        String token = agentToken(user, true, false);
        send(token, PING).andExpect(status().isOk());
        JsonNode agents = agentsOf(user);
        assertThat(agents.path("address").asString()).startsWith("http://localhost/").endsWith("/mcp");
        JsonNode agent = agents.path("agents").path(0);
        assertThat(agent.path("app").asString()).isEqualTo("Claude");
        assertThat(agent.path("write").asBoolean()).isTrue();
        assertThat(agent.path("outsideApps").asBoolean()).isFalse();
        assertThat(agent.path("lastUsedAt").isNull()).isFalse();

        User stranger = account();
        assertThat(agentsOf(stranger).path("agents")).isEmpty();
        String id = agent.path("id").asString();
        mvc.perform(delete("/connections/agents/" + id).header("Authorization", session(stranger)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorKey").value("MCP_AGENT_NOT_FOUND"));
        send(token, PING).andExpect(status().isOk());

        mvc.perform(delete("/connections/agents/" + id).header("Authorization", session(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.agents").isEmpty());
        send(token, PING).andExpect(status().isUnauthorized());
    }

    @Test
    void theSameAppSigningInAgainReplacesItself() throws Exception {
        String client = register(CALLBACK);
        String before = json(trade(client, code(user, client, false, false), VERIFIER)).path("access_token").asString();
        String after = json(trade(client, code(user, client, true, false), VERIFIER)).path("access_token").asString();
        send(before, PING).andExpect(status().isUnauthorized());
        send(after, PING).andExpect(status().isOk());
        assertThat(agentsOf(user).path("agents")).hasSize(1);
    }

    @Test
    void theHourlySweepKeepsWhatIsInUse() throws Exception {
        String token = agentToken(user, true, false);
        register(CALLBACK);
        jdbc.update("UPDATE mcp_clients SET created_at = now() - interval '8 days'");
        oauth.sweep();
        send(token, PING).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_clients", Long.class)).isEqualTo(1);

        jdbc.update("UPDATE mcp_tokens SET expires_at = now() - interval '1 second'");
        oauth.sweep();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mcp_grants", Long.class)).isZero();
    }

    @Test
    void theConsentNeedsASession() throws Exception {
        String client = register(CALLBACK);
        int answer = mvc.perform(asking(get("/connections/agents/authorize"), client, CALLBACK))
                .andReturn().getResponse().getStatus();
        assertThat(answer).isIn(401, 403);
        decide(user, client, json.writeValueAsString(Map.of("write", true))).andExpect(status().isBadRequest());
    }
}
