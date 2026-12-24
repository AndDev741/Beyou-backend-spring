package beyou.beyouapp.backend.mcp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import beyou.beyouapp.backend.domain.common.XpProgress;
import beyou.beyouapp.backend.domain.routine.snapshot.XpDecayStrategy;
import beyou.beyouapp.backend.security.TokenService;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import beyou.beyouapp.backend.user.UserService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What the tests of the MCP server share: the real security chain (filters on, unlike most
 * controller tests here), real accounts, and an agent that signs in the way Claude does.
 */
@AutoConfigureMockMvc
abstract class McpITBase extends AbstractIntegrationTest {

    static final String CALLBACK = "https://claude.ai/api/mcp/auth_callback";
    static final String VERIFIER = "a-verifier-that-is-long-enough-to-be-one-0123456789";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService sessions;
    @Autowired UserRepository users;
    @Autowired UserService userService;

    private final List<User> accounts = new ArrayList<>();
    User user;

    @BeforeEach
    void anAccount() {
        user = account();
    }

    @AfterEach
    void cleanUp() {
        accounts.forEach(account -> users.findById(account.getId()).ifPresent(userService::deleteUser));
        accounts.clear();
        jdbc.update("DELETE FROM mcp_clients");
    }

    User account() {
        User account = new User();
        account.setName("agents");
        account.setEmail("agents-" + UUID.randomUUID() + "@test.com");
        account.setPassword("password123");
        account.setGoogleAccount(false);
        account.setEmailVerified(true);
        account.setTimezone("America/Sao_Paulo");
        account.setLanguageInUse("en");
        account.setCompletedDays(new HashSet<>());
        account.setXpDecayStrategy(XpDecayStrategy.GRADUAL);
        account.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        account = users.saveAndFlush(account);
        accounts.add(account);
        return account;
    }

    String session(User account) {
        return "Bearer " + sessions.generateJwtToken(account);
    }

    // ---- an agent signing in ----

    String register(String callback) throws Exception {
        return json(mvc.perform(post("/oauth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("client_name", "Claude", "redirect_uris", List.of(callback)))))
                .andExpect(status().isCreated())).path("client_id").asString();
    }

    MockHttpServletRequestBuilder asking(MockHttpServletRequestBuilder request, String client, String callback) {
        return request.queryParam("client_id", client).queryParam("redirect_uri", callback)
                .queryParam("response_type", "code").queryParam("code_challenge", challenge(VERIFIER))
                .queryParam("code_challenge_method", "S256").queryParam("state", "st&te");
    }

    ResultActions decide(User person, String client, String decision) throws Exception {
        return mvc.perform(asking(post("/connections/agents/authorize"), client, CALLBACK)
                .header("Authorization", session(person)).contentType(MediaType.APPLICATION_JSON).content(decision));
    }

    String code(User person, String client, boolean write, boolean outsideApps) throws Exception {
        String to = json(decide(person, client, "{\"approve\":true,\"write\":" + write + ",\"outsideApps\":"
                + outsideApps + "}").andExpect(status().isOk())).path("redirect").asString();
        return query(to).get("code");
    }

    ResultActions trade(String client, String code, String verifier) throws Exception {
        return mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "authorization_code").param("client_id", client).param("code", code)
                .param("redirect_uri", CALLBACK).param("code_verifier", verifier));
    }

    ResultActions renew(String client, String refreshToken) throws Exception {
        return mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "refresh_token").param("client_id", client).param("refresh_token", refreshToken));
    }

    /** The whole trip. Returns the access token. */
    String agentToken(User person, boolean write, boolean outsideApps) throws Exception {
        String client = register(CALLBACK);
        return json(trade(client, code(person, client, write, outsideApps), VERIFIER).andExpect(status().isOk()))
                .path("access_token").asString();
    }

    // ---- an agent talking ----

    ResultActions send(String token, String body) throws Exception {
        return mvc.perform(post("/mcp").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(body));
    }

    JsonNode request(String token, String method, Map<String, Object> params) throws Exception {
        return json(send(token, json.writeValueAsString(
                Map.of("jsonrpc", "2.0", "id", 7, "method", method, "params", params))).andExpect(status().isOk()));
    }

    List<String> toolNames(String token) throws Exception {
        List<String> names = new ArrayList<>();
        request(token, "tools/list", Map.of()).path("result").path("tools")
                .forEach(tool -> names.add(tool.path("name").asString()));
        return names;
    }

    JsonNode call(String token, String tool, Map<String, Object> arguments) throws Exception {
        return request(token, "tools/call", Map.of("name", tool, "arguments", arguments)).path("result");
    }

    static String textOf(JsonNode result) {
        return result.path("content").path(0).path("text").asString();
    }

    // ---- small things ----

    JsonNode json(ResultActions answer) throws Exception {
        return json.readTree(answer.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    static Map<String, String> query(String url) {
        Map<String, String> found = new LinkedHashMap<>();
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            found.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return found;
    }

    static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    JsonNode agentsOf(User person) throws Exception {
        return json(mvc.perform(get("/connections/agents").header("Authorization", session(person)))
                .andExpect(status().isOk()));
    }
}
