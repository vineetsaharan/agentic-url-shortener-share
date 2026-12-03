package io.github.vineetsaharan.gateway;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.regex.Pattern;

@Configuration
class EdgeConfig {

    static final int MIN_SECRET_BYTES = 32;
    /** What a short code looks like, so anything else is turned away here and costs the shortener nothing. */
    private static final Pattern SHORT_CODE = Pattern.compile("^/[A-Za-z0-9_-]{3,30}$");

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Only three kinds of request are forwarded. Order matters: the first route that matches wins, so the fixed paths come
     * before the pattern that matches any short code (which "auth" and "urls" also fit).
     */
    @Bean
    RouteLocator routes(RouteLocatorBuilder builder, GatewaySettings settings) {
        String shortener = settings.shortenerUrl();
        return builder.routes()
                .route("auth", r -> r.path("/auth/**").and().method(HttpMethod.POST).uri(shortener))
                .route("urls", r -> r.path("/urls", "/urls/**").uri(shortener))
                .route("redirect", r -> r.path("/*").and().method(HttpMethod.GET)
                        .and().predicate(exchange -> SHORT_CODE.matcher(exchange.getRequest().getPath().value()).matches())
                        // A redirect is safe to repeat, so a brief upstream hiccup is hidden from the caller.
                        .filters(f -> f.retry(retry -> retry.setRetries(2)
                                .setMethods(HttpMethod.GET)
                                .setStatuses(HttpStatus.BAD_GATEWAY, HttpStatus.SERVICE_UNAVAILABLE)
                                .setBackoff(Duration.ofMillis(50), Duration.ofMillis(400), 2, true)))
                        .uri(shortener))
                .build();
    }

    /** Checks tokens exactly as the shortener does (HS256, same secret, issuer, 30 seconds of clock skew). */
    @Bean
    ReactiveJwtDecoder jwtDecoder(GatewaySettings settings, Clock clock) {
        return decoder(settings.jwt(), clock);
    }

    static ReactiveJwtDecoder decoder(GatewaySettings.Jwt jwt, Clock clock) {
        byte[] secret = jwt.secret() == null ? new byte[0] : jwt.secret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("gateway.jwt.secret (SHORTENER_JWT_SECRET) must be set to the shortener's secret and be at least "
                    + MIN_SECRET_BYTES + " bytes long; without it the gateway cannot check tokens");
        }
        SecretKey key = new SecretKeySpec(secret, "HmacSHA256");
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ofSeconds(30));
        timestamps.setClock(clock);
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(timestamps, new JwtIssuerValidator(jwt.issuer()));
        decoder.setJwtValidator(validator);
        return decoder;
    }
}
