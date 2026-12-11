package beyou.beyouapp.backend.domain.connections.google.fake;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import jakarta.annotation.PostConstruct;

/**
 * Stops the server from starting in production with the fake Google switched on. Without this
 * the start would still fail, since neither Google bean exists in that combination, but with a
 * message about a missing bean that says nothing of the cause.
 */
@Configuration
@Profile("prod")
@ConditionalOnProperty(name = "connections.google.fake", havingValue = "true")
public class FakeGoogleProdGuard {

    @PostConstruct
    void refuse() {
        throw new IllegalStateException(
                "CONNECTIONS_GOOGLE_FAKE must not be true in production. "
                        + "It replaces Google with an in-memory stand-in that accepts any sign-in.");
    }
}
