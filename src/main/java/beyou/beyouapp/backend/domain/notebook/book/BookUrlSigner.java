package beyou.beyouapp.backend.domain.notebook.book;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Signs and checks the links the book reader loads a PDF from.
 *
 * <p>The reader is pdf.js fetching a URL, in a browser tab and in the phone's DOM component. It
 * reads a long book over hours and asks for byte ranges as pages scroll in, and it cannot renew
 * a 15-minute JWT halfway through. So the link carries its own proof, the way the profile photo's
 * does ({@code PhotoUrlSigner}): an HMAC over the source, its owner and an expiry, minted by
 * {@code GET /notebook/sources/{id}/file-url} for the owner only and checked by the unauthenticated
 * {@code GET /notebook/book-files/{id}}.
 *
 * <p>The owner is inside the signed payload and the check takes it from the row, so a link minted
 * for one account opens nothing of another's, even with a source id that exists.
 *
 * <p>The key is derived from {@code TOKEN_SECRET} with its own label: a book signature is useless
 * as a photo signature or a JWT, and the reverse.
 */
@Component
public class BookUrlSigner {

    private static final String HMAC = "HmacSHA256";

    /** Domain separation. Changing this string invalidates every link already minted. */
    private static final byte[] KEY_LABEL = "beyou-book-url-v1".getBytes(StandardCharsets.UTF_8);

    private final byte[] key;
    private final Duration ttl;

    /**
     * @param ttlMinutes how long a link stays usable. Twelve hours: a study session with the tab
     *                   left open still scrolls, and a link that leaked into a log dies the same day.
     */
    public BookUrlSigner(@Value("${api.security.token.secret}") String tokenSecret,
                         @Value("${app.book-url-ttl-minutes:720}") long ttlMinutes) {
        this.key = hmac(tokenSecret.getBytes(StandardCharsets.UTF_8), KEY_LABEL);
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    /** A minted link's query string and when it stops working. */
    public record Signed(String query, Instant expiresAt) {
    }

    public Signed sign(UUID sourceId, UUID userId) {
        Instant expiresAt = Instant.now().plus(ttl);
        long exp = expiresAt.getEpochSecond();
        return new Signed("?exp=" + exp + "&sig=" + signature(sourceId, userId, exp), Instant.ofEpochSecond(exp));
    }

    /** True when {@code sig} was minted here for this source and owner and has not expired. */
    public boolean isValid(UUID sourceId, UUID userId, String exp, String sig) {
        if (exp == null || sig == null) {
            return false;
        }
        long expiresAt;
        try {
            expiresAt = Long.parseLong(exp);
        } catch (NumberFormatException malformed) {
            return false;
        }
        if (Instant.now().getEpochSecond() > expiresAt) {
            return false;
        }
        // Constant time, so a guessed signature cannot be walked out byte by byte.
        return MessageDigest.isEqual(signature(sourceId, userId, expiresAt).getBytes(StandardCharsets.UTF_8),
                sig.getBytes(StandardCharsets.UTF_8));
    }

    /** The hex signature of one link. Public for the tests that need an expired but genuine one. */
    public String signature(UUID sourceId, UUID userId, long expiresAt) {
        byte[] payload = ("book:" + sourceId + ":" + userId + ":" + expiresAt).getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(hmac(key, payload));
    }

    private static byte[] hmac(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            return mac.doFinal(message);
        } catch (Exception e) {
            // HmacSHA256 is mandatory on every JRE and the key is never empty here.
            throw new IllegalStateException("Could not sign the book link", e);
        }
    }
}
