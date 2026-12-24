package beyou.beyouapp.backend.domain.connections.befree;

import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi;

/**
 * Everything this server asks of beFree: the sign-in steps of OAuth 2.1 and the two MCP calls
 * the assistant needs. The methods are {@link McpAppApi}'s; this interface only says which app
 * is meant, so a class asks for beFree and is not handed another app.
 *
 * <p>beFree is the owner's finance ledger, a separate server. It publishes its tools over MCP
 * at {@code /mcp} and is its own authorization server: a client registers itself, the person
 * allows it on beFree's own screen (reading, or reading and changing), and the tokens that come
 * back open {@code /mcp}. Its refresh token is replaced on every renewal; the one presented
 * keeps working for a minute, and when it turns up after that beFree ends the whole connection.
 *
 * <p>{@link BefreeHttpApi} is the real one. {@code fake/FakeBefreeApi} stands in for tests.
 */
public interface BefreeApi extends McpAppApi {
}
