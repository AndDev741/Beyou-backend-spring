package beyou.beyouapp.backend.domain.connections.notion;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import beyou.beyouapp.backend.domain.connections.mcp.McpHttpClient;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link NotionApi} over HTTP. The protocol is {@link McpHttpClient}'s; what is Notion's own is
 * the profile below, written from Notion's guide for MCP clients:
 * <ul>
 *   <li>the sign-in addresses are read from Notion's metadata document, not written here;</li>
 *   <li>registration names the grant types and that there is no client secret;</li>
 *   <li>the consent address and every token request name {@code <url>/mcp} as the resource the
 *       token is for, and the consent address asks for the screen to be shown every time, so a
 *       person who connects again can pick another workspace;</li>
 *   <li>a grant always covers changing things: Notion offers no read-only grant;</li>
 *   <li>the first token answer names the workspace.</li>
 * </ul>
 *
 * <p><b>Which tools only read.</b> A tool Notion marks read-only counts, and so do the names in
 * {@link #READ_TOOLS}: the ones whose whole purpose is to search or fetch. The list is short on
 * purpose. A tool on neither side is treated as one that changes something and goes through
 * the approval queue, which costs the person a tap and can never cost them a page.
 */
@Component
@ConditionalOnProperty(name = "connections.notion.fake", havingValue = "false", matchIfMissing = true)
public class NotionHttpApi extends McpHttpClient implements NotionApi {

    /** The name Notion shows the person on its consent screen and in its list of connections. */
    static final String CLIENT_NAME = "Beyou";

    /** Tools that search or fetch and nothing else, under the names Notion publishes. */
    static final Set<String> READ_TOOLS = Set.of(
            "notion-search",
            "notion-fetch",
            "notion-get-self",
            "notion-get-user",
            "notion-get-users",
            "notion-get-teams",
            "notion-get-comments",
            "notion-get-tool-access",
            "notion-ai-search",
            "notion-connector-search",
            "search",
            "fetch");

    /** A search across a large workspace takes longer than a ledger query. */
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

    private static final Profile PROFILE = new Profile(
            "Notion",
            CLIENT_NAME,
            null,
            true,
            true,
            Map.of("prompt", "consent"),
            true,
            "workspace_name",
            READ_TOOLS,
            READ_TIMEOUT);

    @Autowired
    public NotionHttpApi(@Value("${connections.notion.url:}") String url, ObjectMapper mapper) {
        super(PROFILE, url, mapper);
    }

    /** For tests, which point it at a server of their own. */
    NotionHttpApi(String url, ObjectMapper mapper, RestClient http) {
        super(PROFILE, url, mapper, http);
    }

    static JdkClientHttpRequestFactory requestFactory() {
        return requestFactory(READ_TIMEOUT);
    }
}
