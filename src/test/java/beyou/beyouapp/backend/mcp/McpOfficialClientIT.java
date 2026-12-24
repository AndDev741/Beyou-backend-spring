package beyou.beyouapp.backend.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.databind.JsonNode;

/**
 * The server as an agent meets it: a real Tomcat with its context path, and the protocol project's
 * own Java client on the other end. The discovery documents live outside the context path, where
 * MockMvc never goes, so this is the only test that can see them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpOfficialClientIT extends McpITBase {

    @LocalServerPort int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("from the 401 to the sign-in addresses, following only what the server says")
    void discovery() throws Exception {
        HttpResponse<String> refused = http.send(HttpRequest.newBuilder(at("/api/v1/mcp"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(refused.statusCode()).isEqualTo(401);
        String challenge = refused.headers().firstValue("WWW-Authenticate").orElseThrow();
        String metadata = challenge.replaceAll(".*resource_metadata=\"([^\"]+)\".*", "$1");

        JsonNode resource = document(URI.create(metadata));
        assertThat(resource.path("resource").asString()).isEqualTo(at("/api/v1/mcp").toString());
        String issuer = resource.path("authorization_servers").path(0).asString();
        assertThat(issuer).isEqualTo("http://localhost:" + port);

        JsonNode server = document(URI.create(issuer + "/.well-known/oauth-authorization-server"));
        assertThat(server.path("issuer").asString()).isEqualTo(issuer);
        assertThat(server.path("authorization_endpoint").asString()).endsWith("/oauth/authorize");
        assertThat(server.path("token_endpoint").asString()).isEqualTo(issuer + "/api/v1/oauth/token");
        assertThat(server.path("code_challenge_methods_supported").path(0).asString()).isEqualTo("S256");
        assertThat(http.send(HttpRequest.newBuilder(at("/.well-known/other")).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(404);
    }

    @Test
    void theOfficialClientConnectsListsAndCalls() throws Exception {
        String token = agentToken(user, true, false);
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/api/v1/mcp")
                .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + token))
                .build();
        try (var client = McpClient.sync(transport).build()) {
            McpSchema.InitializeResult hello = client.initialize();
            assertThat(hello.serverInfo().name()).isEqualTo("beyou");
            assertThat(hello.instructions()).contains("getBeyouContext");

            List<String> names = client.listTools().tools().stream().map(McpSchema.Tool::name).toList();
            assertThat(names).contains("getUserHabits", "createUserHabit");

            McpSchema.CallToolResult context = client.callTool(
                    McpSchema.CallToolRequest.builder("getBeyouContext").arguments(Map.of()).build());
            assertThat(context.isError()).isFalse();
            assertThat(context.content().getFirst()).isInstanceOf(McpSchema.TextContent.class);
        }
    }

    private JsonNode document(URI address) throws Exception {
        HttpResponse<String> answer = http.send(HttpRequest.newBuilder(address).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(answer.statusCode()).as(address.toString()).isEqualTo(200);
        assertThat(answer.headers().firstValue("Access-Control-Allow-Origin")).contains("*");
        return json.readTree(answer.body());
    }

    private URI at(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
