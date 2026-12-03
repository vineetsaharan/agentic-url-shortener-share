package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Issues short-lived access tokens. There is no refresh token in the baseline; clients log in again. */
@Service
public class TokenService {

    public static final String ISSUER = "shortener-service";

    /** Authentication methods references (RFC 8176): the password alone. */
    public static final List<String> PASSWORD_ONLY = List.of("pwd");
    /** The password plus a one-time code delivered out of band. */
    public static final List<String> PASSWORD_AND_OTP = List.of("pwd", "otp");

    public record Token(String value, Duration lifetime) { }

    private final JwtEncoder encoder;
    private final Clock clock;
    private final Duration ttl;

    public TokenService(JwtEncoder encoder, Clock clock, ShortenerProperties properties) {
        this.encoder = encoder;
        this.clock = clock;
        this.ttl = properties.auth().tokenTtl();
    }

    public Token issue(User user) {
        return issue(user, PASSWORD_ONLY);
    }

    /** The {@code amr} claim records how the user proved who they are, so downstream checks can ask for more. */
    public Token issue(User user, List<String> authenticationMethods) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(String.valueOf(user.getId()))
                .claim("username", user.getUsername())
                .claim("amr", authenticationMethods)
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .id(UUID.randomUUID().toString())
                .build();
        String value = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        return new Token(value, ttl);
    }
}
