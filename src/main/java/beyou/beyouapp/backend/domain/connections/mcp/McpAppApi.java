package beyou.beyouapp.backend.domain.connections.mcp;

import java.util.List;
import java.util.Map;

/**
 * Everything this server asks of an outside app that publishes its tools over MCP behind its
 * own OAuth 2.1 sign-in: the sign-in steps, and the two MCP calls the assistant needs.
 *
 * <p>Such an app is its own authorization server. A client registers itself, the person allows
 * it on the app's own screen, and the tokens that come back open the MCP endpoint. There is no
 * client secret anywhere; PKCE and an exact redirect address tie a code to the client that
 * asked.
 *
 * <p>Each app has an interface of its own that adds nothing ({@code BefreeApi},
 * {@code NotionApi}), so a class can ask for the one it means. {@link McpHttpClient} is the
 * real one for all of them. Every method throws {@link McpAppException} and nothing else.
 */
public interface McpAppApi {

    /** False when the server has no address for the app. The clients then show nothing about it. */
    boolean available();

    /**
     * Registers this server as a client that returns to {@code redirectUri}.
     *
     * @return the client id the app issued
     */
    String register(String redirectUri);

    /**
     * The address of the app's consent screen.
     *
     * @param wantsWrite what the person asked for here. The real apps do not take it: what is
     *                   allowed is decided on their screen. Only a stand-in reads it, to grant
     *                   what a person would have ticked
     */
    String authUrl(String clientId, String redirectUri, String state, String codeChallenge, boolean wantsWrite);

    Tokens exchange(String clientId, String redirectUri, String code, String codeVerifier);

    /**
     * A new access token. The apps also issue a new refresh token every time and retire the one
     * presented soon after; a retired one that turns up later ends the whole connection, so the
     * caller has to keep the new one at once.
     */
    Tokens refresh(String clientId, String refreshToken);

    /** @return false when the app did not confirm */
    boolean revoke(String token);

    /**
     * The same, for an app whose revocation endpoint wants to be told which client is asking.
     *
     * @return false when the app did not confirm
     */
    default boolean revoke(String clientId, String token) {
        return revoke(token);
    }

    /**
     * The name the app gives itself as the issuer of its codes, or null when it publishes none.
     * A redirect that names another issuer did not come from this app (RFC 9207).
     */
    default String issuer() {
        return null;
    }

    /** The tools this token may call. A token that may only read is not shown the others. */
    List<ToolInfo> listTools(String accessToken);

    /** Runs one tool. A tool that refuses answers with {@link ToolResult#error()} set, not an exception. */
    ToolResult callTool(String accessToken, String name, Map<String, Object> arguments);

    /**
     * @param write   whether the person allowed changing things in the app, not only reading
     * @param account what the app calls the place the person connected (a workspace's name),
     *                given with the first tokens only. Null when the app says nothing
     */
    record Tokens(String accessToken, long expiresInSeconds, String refreshToken, boolean write, String account) {

        public Tokens(String accessToken, long expiresInSeconds, String refreshToken, boolean write) {
            this(accessToken, expiresInSeconds, refreshToken, write, null);
        }
    }

    /**
     * @param inputSchema the JSON schema of the arguments, as the app publishes it
     * @param readOnly    whether the tool is known to change nothing. A tool that is not is
     *                    treated as one that changes things
     */
    record ToolInfo(String name, String title, String description, Map<String, Object> inputSchema,
            boolean readOnly) {}

    record ToolResult(String text, boolean error) {}
}
