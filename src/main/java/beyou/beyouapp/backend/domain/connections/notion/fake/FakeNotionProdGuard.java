package beyou.beyouapp.backend.domain.connections.notion.fake;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import jakarta.annotation.PostConstruct;

/**
 * Stops the server from starting in production with the fake Notion switched on. Without this
 * the start would still fail, since neither Notion bean exists in that combination, but with a
 * message about a missing bean that says nothing of the cause.
 */
@Configuration
@Profile("prod")
@ConditionalOnProperty(name = "connections.notion.fake", havingValue = "true")
public class FakeNotionProdGuard {

    @PostConstruct
    void refuse() {
        throw new IllegalStateException(
                "CONNECTIONS_NOTION_FAKE must not be true in production. "
                        + "It replaces Notion with an in-memory stand-in that asks nobody to sign in.");
    }
}
