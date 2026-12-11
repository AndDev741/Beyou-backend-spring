package beyou.beyouapp.backend.domain.connections.google;

/**
 * A call to Google that did not go through, sorted by what the person can do about it.
 * {@link GoogleApi} throws nothing else.
 */
public class GoogleApiException extends RuntimeException {

    public enum Kind {
        /** Google no longer honours the stored grant: revoked, expired, or the password changed. */
        GRANT_REVOKED,
        /** The token does not cover this call. The person has to grant more. */
        INSUFFICIENT_SCOPE,
        /** The API is switched off in the Google Cloud project. Only the operator can fix it. */
        API_DISABLED,
        /** The thing asked for is not there (a message id the model made up, mostly). */
        NOT_FOUND,
        /** Everything else: a timeout, a 5xx, an answer that could not be read. */
        FAILED
    }

    private final Kind kind;

    public GoogleApiException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public GoogleApiException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
