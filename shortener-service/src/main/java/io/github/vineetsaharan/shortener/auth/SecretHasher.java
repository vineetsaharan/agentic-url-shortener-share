package io.github.vineetsaharan.shortener.auth;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

/**
 * Keyed hashing (HMAC-SHA256) for values we need to compare but never want to store in the clear: device identifiers
 * and one-time codes. The key is the service's signing key, so a stolen database alone cannot be used to test guesses.
 * A purpose label keeps a hash made for one use from being valid for another.
 */
@Component
public class SecretHasher {

    private final SecretKey key;

    public SecretHasher(SecretKey jwtKey) {
        this.key = jwtKey;
    }

    public String hash(String purpose, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(purpose.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is required on every Java platform", e);
        }
    }
}
