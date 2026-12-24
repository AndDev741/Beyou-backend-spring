package beyou.beyouapp.backend.domain.connections.befree;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import beyou.beyouapp.backend.domain.connections.mcp.McpHttpClient;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link BefreeApi} over HTTP. The protocol is {@link McpHttpClient}'s; what is beFree's own is
 * the profile below: fixed sign-in paths under {@code /oauth}, a registration that takes a name
 * and an address, a grant that may change the ledger only when its scope holds {@code write},
 * and tools that say themselves whether they only read.
 */
@Component
@ConditionalOnProperty(name = "connections.befree.fake", havingValue = "false", matchIfMissing = true)
public class BefreeHttpApi extends McpHttpClient implements BefreeApi {

    /** The name beFree shows the person on its consent screen and in its list of connected apps. */
    static final String CLIENT_NAME = "Beyou";

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(20);

    private static final Profile PROFILE = new Profile(
            "beFree",
            CLIENT_NAME,
            new Paths("/oauth/register", "/oauth/authorize", "/oauth/token", "/oauth/revoke"),
            false,
            false,
            Map.of(),
            false,
            null,
            Set.of(),
            READ_TIMEOUT);

    @Autowired
    public BefreeHttpApi(@Value("${connections.befree.url:}") String url, ObjectMapper mapper) {
        super(PROFILE, url, mapper);
    }

    /** For tests, which point it at a server of their own. */
    BefreeHttpApi(String url, ObjectMapper mapper, RestClient http) {
        super(PROFILE, url, mapper, http);
    }

    static JdkClientHttpRequestFactory requestFactory() {
        return requestFactory(READ_TIMEOUT);
    }
}
