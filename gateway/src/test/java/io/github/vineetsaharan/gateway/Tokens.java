package io.github.vineetsaharan.gateway;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/** Mints tokens the way the shortener does, and the broken ones an attacker would try. */
final class Tokens {

    static final String SECRET = "test-secret-that-is-at-least-32-bytes-long!";
    static final String ISSUER = "shortener-service";

    private Tokens() {
    }

    static String valid() {
        return mint(SECRET, ISSUER, Instant.now().minusSeconds(5), Instant.now().plusSeconds(600));
    }

    static String expired() {
        return mint(SECRET, ISSUER, Instant.now().minusSeconds(900), Instant.now().minusSeconds(300));
    }

    static String signedWithAnotherSecret() {
        return mint("a-completely-different-secret-of-32-bytes!!", ISSUER, Instant.now().minusSeconds(5), Instant.now().plusSeconds(600));
    }

    static String fromAnotherIssuer() {
        return mint(SECRET, "someone-else", Instant.now().minusSeconds(5), Instant.now().plusSeconds(600));
    }

    /** A token that claims no signature is needed. A verifier that honours the header it is given would accept it. */
    static String unsigned() {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(("{\"iss\":\"" + ISSUER + "\",\"sub\":\"mallory\",\"exp\":"
                + Instant.now().plusSeconds(600).getEpochSecond() + "}").getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + ".";
    }

    private static String mint(String secret, String issuer, Instant issuedAt, Instant expiresAt) {
        SecretKeySpec key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).subject("alice").issuedAt(issuedAt).expiresAt(expiresAt).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
