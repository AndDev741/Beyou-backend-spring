package beyou.beyouapp.backend.domain.connections.mcp;

/**
 * A call to an outside app behind MCP that did not go through, sorted by what can be done
 * about it. {@link McpAppApi} throws nothing else.
 */
public class McpAppException extends RuntimeException {

    public enum Kind {
        /** The app no longer honours the token: the person cut the connection, or it ran out. */
        UNAUTHORIZED,
        /** The app said no to a sign-in step: a wrong code, an address it does not send codes to. */
        REFUSED,
        /** The server could not be reached at all. Nothing was sent, so nothing was done. */
        UNREACHABLE,
        /** Everything else: a timeout, a 5xx, an answer that could not be read. */
        FAILED
    }

    private final Kind kind;

    public McpAppException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public McpAppException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
