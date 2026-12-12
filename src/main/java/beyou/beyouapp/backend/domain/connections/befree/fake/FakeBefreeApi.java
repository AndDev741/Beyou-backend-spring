package beyou.beyouapp.backend.domain.connections.befree.fake;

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

import beyou.beyouapp.backend.domain.connections.befree.BefreeApi;
import beyou.beyouapp.backend.domain.connections.befree.BefreeApiException;
import beyou.beyouapp.backend.domain.connections.befree.BefreeApiException.Kind;
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import lombok.extern.slf4j.Slf4j;

/**
 * A beFree that lives in memory, for the tests and the end-to-end stack. Switched on with
 * {@code connections.befree.fake=true} and refused under the {@code prod} profile.
 *
 * <p>It keeps the rules of the real one that the code around it depends on, so a test that
 * passes here means something:
 * <ul>
 *   <li>a code is tied to the client that asked and to its PKCE challenge, and is good once;</li>
 *   <li>every renewal hands out a new refresh token and retires the one presented (at once,
 *       where beFree allows it a minute more and then ends the connection it belonged to:
 *       either way a stale token reads as a cut grant);</li>
 *   <li>a connection allowed only to read is not shown the tools that change the ledger, and
 *       is refused when it calls one anyway;</li>
 *   <li>a tool that refuses answers with an error result, not an exception.</li>
 * </ul>
 *
 * <p>The consent screen is skipped: {@link #authUrl} returns a path straight back into the app
 * with a code this class recognises, granting what the person asked for in Beyou, as someone
 * who ticked the matching box on beFree's screen would have.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "connections.befree.fake", havingValue = "true")
@Slf4j
public class FakeBefreeApi implements BefreeApi {

    static final String CODE_PREFIX = "fake-befree-code.";
    private static final String REFRESH_PREFIX = "fake-befree-refresh.";
    private static final String ACCESS_PREFIX = "fake-befree-access.";

    public static final String MONTH_SUMMARY = "get_month_summary";
    public static final String LIST_TRANSACTIONS = "list_transactions";
    public static final String ADD_TRANSACTION = "add_transaction";
    public static final String SET_BUDGET = "set_budget";

    /** One change the stand-in was asked to make. */
    public record Change(String tool, Map<String, Object> arguments) {}

    private record Grant(boolean write, String refreshToken) {}

    private final AtomicLong counter = new AtomicLong(1);
    private final Set<String> clients = ConcurrentHashMap.newKeySet();
    private final Set<String> spentCodes = ConcurrentHashMap.newKeySet();
    private final Map<String, Grant> grants = new ConcurrentHashMap<>();
    private final List<Change> ledger = new CopyOnWriteArrayList<>();
    private volatile boolean unreachable;

    public FakeBefreeApi() {
        log.warn("connections.befree.fake is on: beFree is an in-memory stand-in, nothing reaches a real ledger");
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
        return "/?code=" + CODE_PREFIX + (wantsWrite ? "w" : "r") + "." + clientId + "." + codeChallenge
                + "&state=" + state;
    }

    @Override
    public Tokens exchange(String clientId, String redirectUri, String code, String codeVerifier) {
        up();
        String[] parts = code == null || !code.startsWith(CODE_PREFIX)
                ? new String[0] : code.substring(CODE_PREFIX.length()).split("\\.");
        if (parts.length != 3 || !clients.contains(clientId) || !parts[1].equals(clientId)
                || codeVerifier == null || !BefreeConnectionService.challengeOf(codeVerifier).equals(parts[2])
                // Spent the moment it is presented, right or wrong, as the real one does.
                || !spentCodes.add(code)) {
            throw new BefreeApiException(Kind.REFUSED, "Not a code the fake beFree issued to this client");
        }
        String grantId = "g" + counter.getAndIncrement();
        return issue(grantId, parts[0].equals("w"));
    }

    @Override
    public Tokens refresh(String clientId, String refreshToken) {
        up();
        String grantId = grantOf(refreshToken, REFRESH_PREFIX);
        Grant grant = grantId == null ? null : grants.get(grantId);
        if (grant == null || !grant.refreshToken().equals(refreshToken)) {
            throw new BefreeApiException(Kind.UNAUTHORIZED, "The fake beFree retired that refresh token");
        }
        return issue(grantId, grant.write());
    }

    private Tokens issue(String grantId, boolean write) {
        long n = counter.getAndIncrement();
        String refreshToken = REFRESH_PREFIX + grantId + "." + n;
        grants.put(grantId, new Grant(write, refreshToken));
        return new Tokens(ACCESS_PREFIX + grantId + "." + n, 3600, refreshToken, write);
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
        boolean write = grant(accessToken).write();
        return catalog().stream().filter(tool -> write || tool.readOnly()).toList();
    }

    @Override
    public ToolResult callTool(String accessToken, String name, Map<String, Object> arguments) {
        Grant grant = grant(accessToken);
        Map<String, Object> given = arguments == null ? Map.of() : arguments;
        return switch (name == null ? "" : name) {
            case MONTH_SUMMARY -> new ToolResult("Month " + given.getOrDefault("month", "2026-12")
                    + ": income 3200.00 EUR, spent 1840.50 EUR. Biggest categories: Rent 950.00, Groceries 420.10. "
                    + "Left in the budget: 310.00 EUR.", false);
            case LIST_TRANSACTIONS -> {
                StringBuilder text = new StringBuilder("2026-12-01 Rent -950.00 EUR\n2026-12-03 Groceries -64.20 EUR");
                for (Change change : ledger) {
                    if (change.tool().equals(ADD_TRANSACTION)) {
                        text.append('\n').append(change.arguments().get("description")).append(' ')
                                .append(change.arguments().get("amount")).append(" EUR");
                    }
                }
                yield new ToolResult(text.toString(), false);
            }
            case ADD_TRANSACTION, SET_BUDGET -> {
                if (!grant.write()) {
                    yield new ToolResult("This connection may only read.", true);
                }
                if (given.get("amount") == null) {
                    yield new ToolResult("amount is required", true);
                }
                ledger.add(new Change(name, new LinkedHashMap<>(given)));
                yield new ToolResult(name.equals(ADD_TRANSACTION) ? "Recorded." : "Budget set.", false);
            }
            default -> new ToolResult("Unknown tool: " + name, true);
        };
    }

    private Grant grant(String accessToken) {
        up();
        String grantId = grantOf(accessToken, ACCESS_PREFIX);
        Grant grant = grantId == null ? null : grants.get(grantId);
        if (grant == null) {
            throw new BefreeApiException(Kind.UNAUTHORIZED, "The fake beFree does not know that access token");
        }
        return grant;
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
            throw new BefreeApiException(Kind.UNREACHABLE, "The fake beFree is switched to unreachable");
        }
    }

    private static List<ToolInfo> catalog() {
        List<ToolInfo> tools = new ArrayList<>();
        tools.add(new ToolInfo(MONTH_SUMMARY, "Month summary", "Income, spending and what is left in the "
                + "budget for one month.", schema(List.of(), property("month", "string", "The month as yyyy-MM. Omit for the current one")), true));
        tools.add(new ToolInfo(LIST_TRANSACTIONS, "List transactions", "The transactions of one month, newest last.",
                schema(List.of(), property("month", "string", "The month as yyyy-MM"),
                        property("category", "string", "Only this category")), true));
        tools.add(new ToolInfo(ADD_TRANSACTION, "Add a transaction", "Records one expense or income in the ledger.",
                schema(List.of("amount", "description"), property("amount", "number", "Negative for an expense, in EUR"),
                        property("description", "string", "What it was"),
                        property("category", "string", "The category's name"),
                        property("date", "string", "The day as yyyy-MM-dd. Omit for today")), false));
        tools.add(new ToolInfo(SET_BUDGET, "Set a budget", "Sets the monthly budget of one category.",
                schema(List.of("category", "amount"), property("category", "string", "The category's name"),
                        property("amount", "number", "The monthly limit in EUR")), false));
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
    public List<Change> ledger() {
        return List.copyOf(ledger);
    }

    /** As if the person cut every connection in beFree: the next call with any token is refused. */
    public void cutEveryConnection() {
        grants.clear();
    }

    /** As if beFree's server were down: nothing can be sent to it. */
    public void setUnreachable(boolean unreachable) {
        this.unreachable = unreachable;
    }

    /** How many grants are alive. A reconnect that leaves two has leaked one. */
    public int liveGrants() {
        return grants.size();
    }
}
