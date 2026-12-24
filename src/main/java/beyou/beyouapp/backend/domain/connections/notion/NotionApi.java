package beyou.beyouapp.backend.domain.connections.notion;

import beyou.beyouapp.backend.domain.connections.mcp.McpAppApi;

/**
 * Everything this server asks of Notion: the sign-in steps of OAuth 2.1 and the two MCP calls
 * the assistant needs. The methods are {@link McpAppApi}'s; this interface only says which app
 * is meant.
 *
 * <p>Notion runs a hosted MCP server at {@code mcp.notion.com}. A client registers itself, the
 * person picks a workspace on Notion's own screen, and the tokens that come back open
 * {@code /mcp} for what that person can see there. A grant has no read-only form: it covers
 * everything the tools do, so how far the assistant goes is decided on Beyou's side alone.
 *
 * <p>{@link NotionHttpApi} is the real one. {@code fake/FakeNotionApi} stands in for tests.
 */
public interface NotionApi extends McpAppApi {
}
