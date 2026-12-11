package beyou.beyouapp.backend.domain.connections;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Encrypts the refresh tokens of connected accounts before they reach the database, with
 * AES-256-GCM and a fresh nonce per value.
 *
 * <p>The key is {@code CONNECTIONS_TOKEN_KEY} (32 bytes, base64) when it is set. Otherwise it
 * is derived from the JWT signing secret with HKDF-SHA256 under a label of its own, so a
 * deployment needs no new secret to start and the derived key is not the signing key. Setting
 * {@code CONNECTIONS_TOKEN_KEY} later, or rotating the JWT secret without it, makes the stored
 * tokens unreadable: {@link #decrypt} then fails, the account is marked for reconnecting and
 * the person connects again. Nothing else is lost.
 *
 * <p>A database dump alone does not give anybody a person's mail. That is the whole point of
 * this class.
 */
@Component
public class TokenCipher {

    private static final String PREFIX = "v1:";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final byte[] HKDF_INFO = "beyou-connections-token-v1".getBytes(StandardCharsets.UTF_8);

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public TokenCipher(@Value("${connections.token-key:}") String configuredKey,
            @Value("${api.security.token.secret}") String jwtSecret) {
        this.key = new SecretKeySpec(keyBytes(configuredKey, jwtSecret), "AES");
    }

    private static byte[] keyBytes(String configuredKey, String jwtSecret) {
        if (configuredKey != null && !configuredKey.isBlank()) {
            byte[] decoded = Base64.getDecoder().decode(configuredKey.trim());
            if (decoded.length != 32) {
                throw new IllegalStateException("CONNECTIONS_TOKEN_KEY must be 32 bytes in base64, got "
                        + decoded.length + " bytes");
            }
            return decoded;
        }
        return hkdf(jwtSecret.getBytes(StandardCharsets.UTF_8));
    }

    /** HKDF-SHA256 (RFC 5869) with an all-zero salt, one block: exactly the 32 bytes AES-256 takes. */
    private static byte[] hkdf(byte[] secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] pseudoRandomKey = mac.doFinal(secret);
            mac.init(new SecretKeySpec(pseudoRandomKey, "HmacSHA256"));
            mac.update(HKDF_INFO);
            mac.update((byte) 1);
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not derive the connections token key", e);
        }
    }

    public String encrypt(String plain) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            ByteBuffer out = ByteBuffer.allocate(nonce.length + sealed.length);
            out.put(nonce).put(sealed);
            return PREFIX + Base64.getEncoder().encodeToString(out.array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt a connection token", e);
        }
    }

    /**
     * @throws IllegalStateException when the value was written under another key or was
     *                               altered. The caller treats that as a grant it no longer has
     */
    public String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw new IllegalStateException("Not a connection token this version wrote");
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, NONCE_BYTES));
            byte[] plain = cipher.doFinal(all, NONCE_BYTES, all.length - NONCE_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Could not decrypt a connection token", e);
        }
    }
}
