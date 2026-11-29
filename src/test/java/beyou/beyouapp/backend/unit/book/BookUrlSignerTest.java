package beyou.beyouapp.backend.unit.book;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.notebook.book.BookUrlSigner;

/** The signed book link names its source and its owner, and dies at its expiry. */
class BookUrlSignerTest {

    private final BookUrlSigner signer = new BookUrlSigner("a-token-secret-for-tests", 720);
    private final UUID source = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();

    @Test
    void aMintedLinkIsValidForItsSourceAndOwnerOnly() {
        BookUrlSigner.Signed signed = signer.sign(source, owner);
        String exp = param(signed.query(), "exp");
        String sig = param(signed.query(), "sig");

        assertThat(sig).matches("[0-9a-f]{64}");
        assertThat(signed.expiresAt()).isAfter(Instant.now().plusSeconds(11 * 3600));
        assertThat(signer.isValid(source, owner, exp, sig)).isTrue();
        assertThat(signer.isValid(source, UUID.randomUUID(), exp, sig)).isFalse();
        assertThat(signer.isValid(UUID.randomUUID(), owner, exp, sig)).isFalse();
        assertThat(signer.isValid(source, owner, String.valueOf(Long.parseLong(exp) + 1), sig)).isFalse();
        assertThat(signer.isValid(source, owner, exp, null)).isFalse();
        assertThat(signer.isValid(source, owner, "soon", sig)).isFalse();
    }

    @Test
    void anExpiredLinkIsRefusedEvenWithAGenuineSignature() {
        long past = Instant.now().minusSeconds(1).getEpochSecond();

        assertThat(signer.isValid(source, owner, String.valueOf(past), signer.signature(source, owner, past))).isFalse();
    }

    /** Another secret signs differently: a link minted elsewhere opens nothing here. */
    @Test
    void theSecretIsPartOfTheSignature() {
        long exp = Instant.now().plusSeconds(60).getEpochSecond();
        String elsewhere = new BookUrlSigner("another-secret", 720).signature(source, owner, exp);

        assertThat(signer.isValid(source, owner, String.valueOf(exp), elsewhere)).isFalse();
    }

    private static String param(String query, String name) {
        for (String pair : query.substring(1).split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv[0].equals(name)) return kv[1];
        }
        throw new AssertionError(name + " missing from " + query);
    }
}
