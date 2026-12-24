package beyou.beyouapp.backend.domain.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The refresh token of a connected Google account is the key to somebody's mailbox. These are
 * the properties that make a database dump useless without the server's own key.
 */
class TokenCipherTest {

    private static final String JWT_SECRET = "a-secret-that-is-long-enough-for-the-tests-0123456789";
    private static final String TOKEN = "1//0gExampleRefreshToken-abc_DEF";

    private final TokenCipher cipher = new TokenCipher("", JWT_SECRET);

    @Test
    @DisplayName("what was encrypted comes back, and the stored text does not contain it")
    void roundTrip() {
        String stored = cipher.encrypt(TOKEN);

        assertThat(stored).startsWith("v1:").doesNotContain(TOKEN);
        assertThat(cipher.decrypt(stored)).isEqualTo(TOKEN);
    }

    @Test
    @DisplayName("the same token encrypts to a different text every time")
    void aFreshNonceEachTime() {
        assertThat(cipher.encrypt(TOKEN)).isNotEqualTo(cipher.encrypt(TOKEN));
    }

    @Test
    @DisplayName("a text altered after it was stored is refused, not decrypted to garbage")
    void tamperingIsNoticed() {
        String stored = cipher.encrypt(TOKEN);
        byte[] raw = Base64.getDecoder().decode(stored.substring(3));
        raw[raw.length - 1] ^= 1;
        String altered = "v1:" + Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> cipher.decrypt(altered)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("another server secret cannot read it")
    void anotherKeyCannotRead() {
        String stored = cipher.encrypt(TOKEN);
        TokenCipher other = new TokenCipher("", JWT_SECRET + "x");

        assertThatThrownBy(() -> other.decrypt(stored)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a configured key wins over the derived one, and the two cannot read each other")
    void theConfiguredKeyIsUsed() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        TokenCipher configured = new TokenCipher(key, JWT_SECRET);
        String stored = configured.encrypt(TOKEN);

        assertThat(new TokenCipher(key, "some-other-secret-entirely-000000000000").decrypt(stored)).isEqualTo(TOKEN);
        assertThatThrownBy(() -> cipher.decrypt(stored)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a configured key of the wrong size stops the server at start")
    void aShortKeyIsRefused() {
        String sixteenBytes = Base64.getEncoder().encodeToString(new byte[16]);

        assertThatThrownBy(() -> new TokenCipher(sixteenBytes, JWT_SECRET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    @DisplayName("text that this class never wrote is refused")
    void unknownFormatIsRefused() {
        assertThatThrownBy(() -> cipher.decrypt("plain-token")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("v1:not base64 !!")).isInstanceOf(IllegalStateException.class);
    }
}
