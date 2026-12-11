package beyou.beyouapp.backend.integration.connections;

import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import beyou.beyouapp.backend.domain.common.XpProgress;
import beyou.beyouapp.backend.domain.connections.ConnectionClient;
import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalService;
import beyou.beyouapp.backend.domain.connections.dto.ConnectionsDTO;
import beyou.beyouapp.backend.domain.connections.google.fake.FakeGoogleApi;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassAi;
import beyou.beyouapp.backend.domain.routine.snapshot.XpDecayStrategy;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;
import beyou.beyouapp.backend.user.UserService;

/**
 * What the tests of the outside-apps feature share: real services over the test database, the
 * in-memory Google ({@link FakeGoogleApi}, on in the test profile), a model endpoint that
 * counts as configured, and the pass's one model call replaced by a mock.
 *
 * <p>One set of mocks for all of them on purpose, so they run in one Spring context. Accounts
 * are committed and deleted afterwards: the services under test open their own short
 * transactions, which could not see a user a test transaction had not committed.
 */
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = {
        "ai.llm.base-url=http://127.0.0.1:9/v1",
        "ai.llm.api-key=test",
        "ai.llm.model=test"
})
public abstract class ConnectionsITBase extends AbstractIntegrationTest {

    @MockitoBean protected AuthenticatedUser authenticatedUser;
    @MockitoBean protected AgentPassAi passAi;

    @Autowired protected GoogleConnectionService connections;
    @Autowired protected ApprovalService approvals;
    @Autowired protected FakeGoogleApi google;
    @Autowired protected UserRepository userRepository;
    @Autowired protected UserService userService;
    @Autowired protected JdbcTemplate jdbc;

    private final List<User> accounts = new ArrayList<>();
    protected User user;

    @BeforeEach
    void anAccount() {
        reset(passAi);
        user = account("en");
        signedInAs(user);
    }

    @AfterEach
    void deleteAccounts() {
        for (User account : accounts) {
            userRepository.findById(account.getId()).ifPresent(userService::deleteUser);
        }
        accounts.clear();
    }

    protected void signedInAs(User account) {
        when(authenticatedUser.getAuthenticatedUser()).thenReturn(account);
    }

    protected User account(String language) {
        User account = new User();
        account.setName("connections");
        account.setEmail("connections-" + UUID.randomUUID() + "@test.com");
        account.setPassword("password123");
        account.setGoogleAccount(false);
        account.setEmailVerified(true);
        account.setTimezone("UTC");
        account.setLanguageInUse(language);
        account.setCompletedDays(new HashSet<>());
        account.setXpDecayStrategy(XpDecayStrategy.GRADUAL);
        account.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        account = userRepository.saveAndFlush(account);
        accounts.add(account);
        return account;
    }

    /** Walks the whole connection: the ticket, the fake consent screen, the way back. */
    protected ConnectionsDTO connect(User account, ConnectionLevel calendar, ConnectionLevel gmail) {
        String authUrl = connections.start(account, calendar, gmail, ConnectionClient.WEB);
        return connections.complete(account, param(authUrl, "code"), param(authUrl, "state"));
    }

    protected static String param(String url, String name) {
        for (String pair : url.substring(url.indexOf('?') + 1).split("&")) {
            if (pair.startsWith(name + "=")) {
                return pair.substring(name.length() + 1);
            }
        }
        throw new AssertionError("No " + name + " in " + url);
    }

    protected long count(String table, User account) {
        Long rows = jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?", Long.class,
                account.getId());
        return rows == null ? 0 : rows;
    }
}
