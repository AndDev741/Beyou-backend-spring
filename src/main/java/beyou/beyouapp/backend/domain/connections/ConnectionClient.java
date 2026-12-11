package beyou.beyouapp.backend.domain.connections;

/**
 * Which app left for Google's consent screen. Google always returns to the web address; the
 * prefix of the OAuth state tells that page whether to finish there or hand the answer to the
 * phone. Mirrored by the CHECK on {@code connection_tickets.client} (V50).
 */
public enum ConnectionClient {
    WEB("gconn.w."),
    MOBILE("gconn.m.");

    private final String statePrefix;

    ConnectionClient(String statePrefix) {
        this.statePrefix = statePrefix;
    }

    /** What the OAuth state starts with. The sign-in flow's state is a bare UUID. */
    public String statePrefix() {
        return statePrefix;
    }
}
