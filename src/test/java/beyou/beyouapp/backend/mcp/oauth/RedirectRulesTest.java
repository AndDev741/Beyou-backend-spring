package beyou.beyouapp.backend.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Where a one-time code may be sent. Everything a phishing app would try has to fail here. */
class RedirectRulesTest {

    private final RedirectRules rules = new RedirectRules(List.of(
            "https://claude.ai/api/mcp/auth_callback", "https://chatgpt.com/connector/oauth/*",
            "cursor://anysphere.cursor-mcp/oauth/callback"));

    @ParameterizedTest
    @ValueSource(strings = {
            "https://claude.ai/api/mcp/auth_callback",
            "https://chatgpt.com/connector/oauth/abc_DEF-123",
            "cursor://anysphere.cursor-mcp/oauth/callback",
            "http://localhost:33418/callback",
            "http://127.0.0.1/callback",
            "http://[::1]:9000/cb?x=1"})
    void allowed(String uri) {
        assertThat(rules.allows(uri)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://claude.ai/api/mcp/auth_callback/",
            "https://claude.ai/api/mcp/auth_callback?next=https://evil.example",
            "https://claude.ai.evil.example/api/mcp/auth_callback",
            "http://claude.ai/api/mcp/auth_callback",
            "https://chatgpt.com/connector/oauth/",
            "https://chatgpt.com/connector/oauth/a/b",
            "https://chatgpt.com/connector/oauth/../../evil",
            "https://chatgpt.com/connector/oauth/a?b=c",
            "https://localhost.evil.example/callback",
            "http://localhost.evil.example/callback",
            "http://localhost@evil.example/callback",
            "http://evil.example#@localhost/",
            "http://user@localhost/callback",
            "http://localhost/callback#fragment",
            "javascript:alert(1)",
            "not an address",
            ""})
    void refused(String uri) {
        assertThat(rules.allows(uri)).isFalse();
    }

    @Test
    void anAddressThatIsMissingOrEndlessIsRefused() {
        assertThat(rules.allows(null)).isFalse();
        assertThat(rules.allows("http://localhost/" + "a".repeat(3000))).isFalse();
    }

    @Test
    @DisplayName("a program on this machine may come back on another port, and on nothing else that differs")
    void loopbackPorts() {
        assertThat(RedirectRules.same("http://localhost:1000/cb", "http://localhost:2000/cb")).isTrue();
        assertThat(RedirectRules.same("http://localhost:1000/cb", "http://localhost:1000/other")).isFalse();
        assertThat(RedirectRules.same("http://localhost:1000/cb", "http://127.0.0.1:1000/cb")).isFalse();
        assertThat(RedirectRules.same("https://claude.ai/a", "https://claude.ai:444/a")).isFalse();
    }
}
