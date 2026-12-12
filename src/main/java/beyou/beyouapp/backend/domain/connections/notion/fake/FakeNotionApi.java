package beyou.beyouapp.backend.domain.connections.notion.fake;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.connections.mcp.McpAppException;
import beyou.beyouapp.backend.domain.connections.mcp.McpAppException.Kind;
import beyou.beyouapp.backend.domain.connections.notion.NotionApi;
import beyou.beyouapp.backend.domain.connections.notion.NotionConnectionService;
import lombok.extern.slf4j.Slf4j;

/**
 * A Notion that lives in memory, for the tests and the end-to-end stack. Switched on with
 * {@code connections.notion.fake=true} and refused under the {@code prod} profile.
 *
 * <p>It keeps the rules of the real one that the code around it depends on, so a test that
 * passes here means something:
 * <ul>
 *   <li>a code is tied to the client that asked and to its PKCE challenge, and is good once;</li>
 *   <li>every renewal hands out a new refresh token and retires the one presented (at once,
 *       where Notion keeps it a short while and then ends the connection it belonged to:
 *       either way a stale token reads as a cut grant);</li>
 *   <li>every grant covers changing things, since Notion has no read-only one;</li>
 *   <li>the first tokens name the workspace, and later ones do not;</li>
 *   <li>a tool that refuses answers with an error result, not an exception.</li>
 * </ul>
 *
 * <p>The consent screen is skipped: {@link #authUrl} returns a path straight back into the app
 * with a code this class recognises and Notion's issuer beside it, as the real return carries.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "connections.notion.fake", havingValue = "true")
@Slf4j
public class FakeNotionApi implements NotionApi {

    static final String CODE_PREFIX = "fake-notion-code.";
    private static final String REFRESH_PREFIX = "fake-notion-refresh.";
    private static final String ACCESS_PREFIX = "fake-notion-access.";

    public static final String ISSUER = "https://fake.notion.test";
    public static final String WORKSPACE = "Fake workspace";
    public static final String SEARCH = "notion-search";
    public static final String FETCH = "notion-fetch";
    public static final String CREATE_PAGES = "notion-create-pages";
    public static final String UPDATE_PAGE = "notion-update-page";
    /** The one page the stand-in starts with. */
    public static final String READING_LIST_ID = "fake-reading-list";

    /** One change the stand-in was asked to make. */
    public record Change(String tool, Map<String, Object> arguments) {}

    private final AtomicLong counter = new AtomicLong(1);
    private final Set<String> clients = ConcurrentHashMap.newKeySet();
    private final Set<String> spentCodes = ConcurrentHashMap.newKeySet();
    /** The refresh token in force for each grant. */
    private final Map<String, String> grants = new ConcurrentHashMap<>();
    private final List<Change> changes = new CopyOnWriteArrayList<>();
    private volatile boolean unreachable;

    public FakeNotionApi() {
        log.warn("connections.notion.fake is on: Notion is an in-memory stand-in, nothing reaches a real workspace");
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String register(String redirectUri) {
        up();
        String clientId = "client_fake" + counter.getAndIncrement();
        clients.add(clientId);
        return clientId;
    }

    @Override
    public String authUrl(String clientId, String redirectUri, String state, String codeChallenge, boolean wantsWrite) {
        // Relative, so it lands on whatever address the app is being served from.
        return "/?code=" + CODE_PREFIX + clientId + "." + codeChallenge + "&state=" + state + "&iss=" + ISSUER;
    }

    @Override
    public String issuer() {
        return ISSUER;
    }

    @Override
    public Tokens exchange(String clientId, String redirectUri, String code, String codeVerifier) {
        up();
        String[] parts = code == null || !code.startsWith(CODE_PREFIX)
                ? new String[0] : code.substring(CODE_PREFIX.length()).split("\\.");
        if (parts.length != 2 || !clients.contains(clientId) || !parts[0].equals(clientId)
                || codeVerifier == null || !NotionConnectionService.challengeOf(codeVerifier).equals(parts[1])
                // Spent the moment it is presented, right or wrong, as the real one does.
                || !spentCodes.add(code)) {
            throw new McpAppException(Kind.REFUSED, "Not a code the fake Notion issued to this client");
        }
        return issue("g" + counter.getAndIncrement(), WORKSPACE);
    }

    @Override
    public Tokens refresh(String clientId, String refreshToken) {
        up();
        String grantId = grantOf(refreshToken, REFRESH_PREFIX);
        String inForce = grantId == null ? null : grants.get(grantId);
        if (inForce == null || !inForce.equals(refreshToken)) {
            throw new McpAppException(Kind.UNAUTHORIZED, "The fake Notion retired that refresh token");
        }
        return issue(grantId, null);
    }

    private Tokens issue(String grantId, String workspace) {
        long n = counter.getAndIncrement();
        String refreshToken = REFRESH_PREFIX + grantId + "." + n;
        grants.put(grantId, refreshToken);
        return new Tokens(ACCESS_PREFIX + grantId + "." + n, 8 * 3600, refreshToken, true, workspace);
    }

    @Override
    public boolean revoke(String token) {
        if (unreachable) {
            return false;
        }
        String grantId = grantOf(token, REFRESH_PREFIX);
        if (grantId != null) {
            grants.remove(grantId);
        }
        return true;
    }

    @Override
    public List<ToolInfo> listTools(String accessToken) {
        requireGrant(accessToken);
        return catalog();
    }

    @Override
    @SuppressWarnings("unchecked")
    public ToolResult callTool(String accessToken, String name, Map<String, Object> arguments) {
        requireGrant(accessToken);
        Map<String, Object> given = arguments == null ? Map.of() : arguments;
        return switch (name == null ? "" : name) {
            case SEARCH -> {
                StringBuilder text = new StringBuilder("Results for \"" + given.getOrDefault("query", "") + "\":\n"
                        + "- Reading list (page, id " + READING_LIST_ID + ") https://www.notion.so/" + READING_LIST_ID);
                for (Change change : changes) {
                    if (change.tool().equals(CREATE_PAGES)) {
                        text.append("\n- ").append(titleOf(change.arguments())).append(" (page)");
                    }
                }
                yield new ToolResult(text.toString(), false);
            }
            case FETCH -> READING_LIST_ID.equals(given.get("id"))
                    ? new ToolResult("# Reading list\n- Deep Work, Cal Newport (finished)\n- Atomic Habits, "
                            + "James Clear (reading, page 120)\n- The Pragmatic Programmer (next)", false)
                    : new ToolResult("Could not find a page with the id " + given.get("id"), true);
            case CREATE_PAGES -> {
                if (!(given.get("pages") instanceof List<?> pages) || pages.isEmpty()) {
                    yield new ToolResult("pages is required and must hold at least one page", true);
                }
                changes.add(new Change(name, new LinkedHashMap<>(given)));
                yield new ToolResult("{\"pages\":[{\"id\":\"fake-page-" + changes.size()
                        + "\",\"url\":\"https://www.notion.so/fake-page-" + changes.size() + "\"}]}", false);
            }
            case UPDATE_PAGE -> {
                if (given.get("page_id") == null) {
                    yield new ToolResult("page_id is required", true);
                }
                changes.add(new Change(name, new LinkedHashMap<>(given)));
                yield new ToolResult("Updated.", false);
            }
            default -> new ToolResult("Unknown tool: " + name, true);
        };
    }

    @SuppressWarnings("unchecked")
    private static String titleOf(Map<String, Object> createArguments) {
        if (createArguments.get("pages") instanceof List<?> pages && !pages.isEmpty()
                && pages.get(0) instanceof Map<?, ?> page && page.get("properties") instanceof Map<?, ?> properties
                && properties.get("title") != null) {
            return String.valueOf(properties.get("title"));
        }
        return "Untitled";
    }

    private void requireGrant(String accessToken) {
        up();
        String grantId = grantOf(accessToken, ACCESS_PREFIX);
        if (grantId == null || !grants.containsKey(grantId)) {
            throw new McpAppException(Kind.UNAUTHORIZED, "The fake Notion does not know that access token");
        }
    }

    private static String grantOf(String token, String prefix) {
        if (token == null || !token.startsWith(prefix)) {
            return null;
        }
        String rest = token.substring(prefix.length());
        int dot = rest.indexOf('.');
        return dot < 0 ? null : rest.substring(0, dot);
    }

    private void up() {
        if (unreachable) {
            throw new McpAppException(Kind.UNREACHABLE, "The fake Notion is switched to unreachable");
        }
    }

    private static List<ToolInfo> catalog() {
        List<ToolInfo> tools = new ArrayList<>();
        tools.add(new ToolInfo(SEARCH, "Search Notion", "Searches the workspace for pages and databases that "
                + "match a query.\n\nReturns each match with its id and address. Use notion-fetch with an id to "
                + "read one.", schema(List.of("query"), property("query", "string", "What to look for")), true));
        tools.add(new ToolInfo(FETCH, "Fetch a page", "Reads one page or database by its id or address.",
                schema(List.of("id"), property("id", "string", "The id or the address of the page")), true));
        Map<String, Object> pages = new LinkedHashMap<>();
        pages.put("type", "array");
        pages.put("description", "The pages to create");
        pages.put("items", Map.of("type", "object", "properties", Map.of(
                "properties", Map.of("type", "object", "description", "The page's properties; title is the one every page has"),
                "content", Map.of("type", "string", "description", "The page's body in Notion-flavoured markdown"))));
        Map<String, Object> createProperties = new LinkedHashMap<>();
        createProperties.put("pages", pages);
        createProperties.put("parent", Map.of("type", "object", "description", "Where the pages go. Omit for a private page"));
        Map<String, Object> createSchema = new LinkedHashMap<>();
        createSchema.put("type", "object");
        createSchema.put("properties", createProperties);
        createSchema.put("required", List.of("pages"));
        tools.add(new ToolInfo(CREATE_PAGES, "Create pages", "Creates one or more pages in the workspace.\n\n"
                + "Each page has properties (at least a title) and a body in markdown.", createSchema, false));
        tools.add(new ToolInfo(UPDATE_PAGE, "Update a page", "Changes the properties or the body of one page.",
                schema(List.of("page_id"), property("page_id", "string", "The id of the page"),
                        property("content", "string", "The new body in markdown")), false));
        return tools;
    }

    @SafeVarargs
    private static Map<String, Object> schema(List<String> required, Map.Entry<String, Map<String, Object>>... properties) {
        Map<String, Object> all = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> property : properties) {
            all.put(property.getKey(), property.getValue());
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", all);
        schema.put("required", required);
        return schema;
    }

    private static Map.Entry<String, Map<String, Object>> property(String name, String type, String description) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", type);
        property.put("description", description);
        return Map.entry(name, property);
    }

    // ---- what a test looks at and switches ----

    /** Every change the stand-in made since the server started, whoever asked. */
    public List<Change> changes() {
        return List.copyOf(changes);
    }

    /** As if the person cut every connection in Notion: the next call with any token is refused. */
    public void cutEveryConnection() {
        grants.clear();
    }

    /** As if Notion's server were down: nothing can be sent to it. */
    public void setUnreachable(boolean unreachable) {
        this.unreachable = unreachable;
    }

    /** How many grants are alive. A reconnect that leaves two has leaked one. */
    public int liveGrants() {
        return grants.size();
    }
}
