package beyou.beyouapp.backend.domain.connections.befree.fake;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import jakarta.annotation.PostConstruct;

/**
 * Stops the server from starting in production with the fake beFree switched on. Without this
 * the start would still fail, since neither beFree bean exists in that combination, but with a
 * message about a missing bean that says nothing of the cause.
 */
@Configuration
@Profile("prod")
@ConditionalOnProperty(name = "connections.befree.fake", havingValue = "true")
public class FakeBefreeProdGuard {

    @PostConstruct
    void refuse() {
        throw new IllegalStateException(
                "CONNECTIONS_BEFREE_FAKE must not be true in production. "
                        + "It replaces beFree with an in-memory stand-in that asks nobody to sign in.");
    }
}
