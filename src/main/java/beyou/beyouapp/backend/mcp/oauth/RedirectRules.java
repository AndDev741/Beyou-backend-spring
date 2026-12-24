package beyou.beyouapp.backend.mcp.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Where a one-time code may be sent.
 *
 * <p>Registration is open to anyone and an app's name is whatever it says it is. If any address
 * were accepted, a stranger could register as "Claude", send people to Beyou's real consent page
 * and collect the codes. So an app outside {@code mcp.oauth.allowed-redirect-uris} cannot even
 * register, except a program on the person's own machine, which answers on a loopback address.
 *
 * <p>An entry is an exact address. One ending in {@code /*} accepts one more path segment, which
 * ChatGPT needs: it gives every connection a callback of its own.
 */
@Component
public class RedirectRules {

    private static final int MAX_LENGTH = 2000;
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_\\-]{1,200}");

    private final List<String> allowed;

    public RedirectRules(@Value("${mcp.oauth.allowed-redirect-uris}") List<String> allowed) {
        this.allowed = allowed.stream().map(String::trim).filter(entry -> !entry.isEmpty()).toList();
    }

    boolean allows(String uri) {
        if (uri == null || uri.length() > MAX_LENGTH) {
            return false;
        }
        return loopback(uri) != null || allowed.stream().anyMatch(entry -> matches(entry, uri));
    }

    private static boolean matches(String entry, String uri) {
        if (!entry.endsWith("/*")) {
            return entry.equals(uri);
        }
        String prefix = entry.substring(0, entry.length() - 1);
        return uri.startsWith(prefix) && SEGMENT.matcher(uri.substring(prefix.length())).matches();
    }

    /** Whether the address an app asks for is one it registered. */
    static boolean same(String registered, String requested) {
        if (registered.equals(requested)) {
            return true;
        }
        String local = loopback(registered);
        return local != null && local.equals(loopback(requested));
    }

    /**
     * A redirect to a program on this machine, reduced to what has to match: host, path and query.
     * The port is left out, because such a program listens on whichever one was free that time
     * (RFC 8252, section 7.3). Null when the address is not a loopback one.
     */
    static String loopback(String uri) {
        if (uri == null) {
            return null;
        }
        try {
            URI parsed = new URI(uri);
            String host = parsed.getHost();
            if (!"http".equals(parsed.getScheme()) || host == null || parsed.getRawFragment() != null
                    || parsed.getRawUserInfo() != null) {
                return null;
            }
            if (!host.equals("localhost") && !host.equals("127.0.0.1") && !host.equals("[::1]")) {
                return null;
            }
            return host + " " + parsed.getRawPath() + " " + parsed.getRawQuery();
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
