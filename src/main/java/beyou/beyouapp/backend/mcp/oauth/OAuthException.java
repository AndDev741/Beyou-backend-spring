package beyou.beyouapp.backend.mcp.oauth;

import lombok.Getter;

/**
 * A refusal in OAuth's own words: an error code from the RFCs a client acts on, and a sentence for
 * whoever debugs it. Kept away from {@code BusinessException}, whose keys are Beyou's.
 */
@Getter
public class OAuthException extends RuntimeException {

    private final String error;

    private OAuthException(String error, String message) {
        super(message);
        this.error = error;
    }

    public static OAuthException invalidRequest(String message) {
        return new OAuthException("invalid_request", message);
    }

    public static OAuthException invalidClient(String message) {
        return new OAuthException("invalid_client", message);
    }

    public static OAuthException invalidGrant(String message) {
        return new OAuthException("invalid_grant", message);
    }

    public static OAuthException invalidRedirect(String message) {
        return new OAuthException("invalid_redirect_uri", message);
    }

    public static OAuthException invalidTarget(String message) {
        return new OAuthException("invalid_target", message);
    }

    public static OAuthException unsupportedGrantType(String message) {
        return new OAuthException("unsupported_grant_type", message);
    }
}
