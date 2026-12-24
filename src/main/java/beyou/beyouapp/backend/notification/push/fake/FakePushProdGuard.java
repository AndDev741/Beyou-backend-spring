package beyou.beyouapp.backend.notification.push.fake;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import jakarta.annotation.PostConstruct;

/**
 * Stops the server from starting in production with the fake push sender switched on. Without
 * this the start would still fail, since neither sender bean exists in that combination, but
 * with a message about a missing bean that says nothing of the cause.
 */
@Configuration
@Profile("prod")
@ConditionalOnProperty(name = "push.fake", havingValue = "true")
public class FakePushProdGuard {

    @PostConstruct
    void refuse() {
        throw new IllegalStateException(
                "PUSH_FAKE must not be true in production. "
                        + "It replaces Firebase with an in-memory stand-in that reaches no phone.");
    }
}
