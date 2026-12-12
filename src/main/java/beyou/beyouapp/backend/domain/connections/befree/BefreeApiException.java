package beyou.beyouapp.backend.domain.connections.befree;

/**
 * A call to beFree that did not go through, sorted by what can be done about it.
 * {@link BefreeApi} throws nothing else.
 */
public class BefreeApiException extends RuntimeException {

    public enum Kind {
        /** beFree no longer honours the token: the person cut the connection, or it ran out. */
        UNAUTHORIZED,
        /** beFree said no to a sign-in step: a wrong code, an address it does not send codes to. */
        REFUSED,
        /** The server could not be reached at all. Nothing was sent, so nothing was done. */
        UNREACHABLE,
        /** Everything else: a timeout, a 5xx, an answer that could not be read. */
        FAILED
    }

    private final Kind kind;

    public BefreeApiException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public BefreeApiException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
