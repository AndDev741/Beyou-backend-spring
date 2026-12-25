package beyou.beyouapp.backend.integration.config;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The frontend's contract types are generated from {@code /v3/api-docs}, so a springdoc or
 * Spring Boot bump that breaks the generator has to fail here, not at the next refresh.
 *
 * <p>The spec is also committed, as {@code openapi.json} at the root of this repository. The
 * frontend's CI compares its own copy with that file and the server's API map reads it from
 * there, so a stale file here is a wrong contract everywhere else.
 */
@SpringBootTest(properties = {
        "springdoc.api-docs.enabled=true",
        "springdoc.writer-with-order-by-keys=true",
        // The fakes behind the e2e suite are never on the production server
        "springdoc.paths-to-exclude=/e2e/**"
})
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class ApiDocsEndpointTest extends AbstractIntegrationTest {

    private static final Path COMMITTED = Path.of("openapi.json");
    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private List<SecurityFilterChain> chains;

    @Test
    void generatesTheSpecWithRoutesAndSchemas() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/habit']").exists())
                .andExpect(jsonPath("$.components.schemas.UserResponseDTO.properties").isNotEmpty());
    }

    @Test
    void theCommittedSpecIsTheOneTheCodeProduces() throws Exception {
        String generated = spec();
        if (Boolean.getBoolean("openapi.write")) {
            Files.writeString(COMMITTED, generated);
        }
        assertThat(Files.readString(COMMITTED))
                .as("openapi.json is stale. Run: ./mvnw test -Dtest=ApiDocsEndpointTest -Dopenapi.write=true")
                .isEqualTo(generated);
    }

    @Test
    void saysWhichRoutesNeedATokenAndWhichOne() throws Exception {
        JsonNode paths = JSON.readTree(spec()).path("paths");
        assertThat(paths.at("/~1auth~1login/post/security")).isEmpty();
        assertThat(paths.at("/~1docs~1blog~1topics~1{key}/get/security")).isEmpty();
        assertThat(paths.at("/~1mcp/post/security/0").has("agentToken")).isTrue();
        // Without one of its own a route has the security at the top, the access token.
        assertThat(paths.at("/~1habit/get").has("security")).isFalse();
        assertThat(paths.at("/~1auth~1oidc~1{provider}~1link/post").has("security")).isFalse();
    }

    /** Whether SecurityConfig lets somebody without a token through. */
    private boolean open(String method, String path) {
        var request = new MockHttpServletRequest(method.toUpperCase(), path.replaceAll("[{}]", ""));
        var nobody = new AnonymousAuthenticationToken("spec", "nobody", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
        return chains.stream().filter(chain -> chain.matches(request)).findFirst().orElseThrow().getFilters().stream()
                .filter(AuthorizationFilter.class::isInstance).map(AuthorizationFilter.class::cast).findFirst().orElseThrow()
                .getAuthorizationManager().authorize(() -> nobody, request).isGranted();
    }

    private String spec() throws Exception {
        byte[] body = mockMvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsByteArray();
        JsonNode root = JSON.readTree(new String(body, StandardCharsets.UTF_8));
        // The host the test happened to answer on. Every route sits under /api/v1 (server.servlet.context-path).
        ((ObjectNode) root).putArray("servers").addObject().put("url", "/api/v1");
        root.path("paths").properties().forEach(route -> route.getValue().properties().forEach(operation -> {
            if (open(operation.getKey(), route.getKey())) {
                ((ObjectNode) operation.getValue()).putArray("security");
            }
        }));
        return JSON.writeValueAsString(root) + "\n";
    }
}
