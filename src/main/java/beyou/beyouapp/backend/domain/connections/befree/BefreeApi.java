package beyou.beyouapp.backend.domain.connections.befree;

import java.util.List;
import java.util.Map;

/**
 * Everything this server asks of beFree: the sign-in steps of OAuth 2.1 and the two MCP calls
 * the assistant needs.
 *
 * <p>beFree is the owner's finance ledger, a separate server. It publishes its tools over MCP
 * at {@code /mcp} and is its own authorization server: a client registers itself, the person
 * allows it on beFree's own screen (reading, or reading and changing), and the tokens that come
 * back open {@code /mcp}. There is no client secret anywhere; PKCE and an exact redirect
 * address tie a code to the client that asked.
 *
 * <p>{@link BefreeHttpApi} is the real one. {@code fake/FakeBefreeApi} stands in for tests.
 * Every method throws {@link BefreeApiException} and nothing else.
 */
public interface BefreeApi {

    /** False when the server has no beFree address. The clients then show nothing about it. */
    boolean available();

    /**
     * Registers this server as a client that returns to {@code redirectUri}.
     *
     * @return the client id beFree issued
     */
    String register(String redirectUri);

    /**
     * The address of beFree's consent screen.
     *
     * @param wantsWrite what the person asked for here. beFree does not take it: the choice
     *                   between reading and changing is made on its screen. Only the stand-in
     *                   reads it, to grant what a person would have ticked
     */
    String authUrl(String clientId, String redirectUri, String state, String codeChallenge, boolean wantsWrite);

    Tokens exchange(String clientId, String redirectUri, String code, String codeVerifier);

    /**
     * A new access token. beFree also issues a new refresh token every time. The one presented
     * keeps working for a minute, and when it turns up after that beFree ends the whole
     * connection, so the caller has to keep the new one at once.
     */
    Tokens refresh(String clientId, String refreshToken);

    /** @return false when beFree did not confirm */
    boolean revoke(String token);

    /** The tools this token may call. A token that may only read is not shown the others. */
    List<ToolInfo> listTools(String accessToken);

    /** Runs one tool. A tool that refuses answers with {@link ToolResult#error()} set, not an exception. */
    ToolResult callTool(String accessToken, String name, Map<String, Object> arguments);

    /**
     * @param write whether the person allowed changing the ledger, not only reading it
     */
    record Tokens(String accessToken, long expiresInSeconds, String refreshToken, boolean write) {}

    /**
     * @param inputSchema the JSON schema of the arguments, as beFree publishes it
     * @param readOnly    beFree's own word that the tool changes nothing. A tool that does not
     *                    say so is treated as one that changes the ledger
     */
    record ToolInfo(String name, String title, String description, Map<String, Object> inputSchema,
            boolean readOnly) {}

    record ToolResult(String text, boolean error) {}
}
