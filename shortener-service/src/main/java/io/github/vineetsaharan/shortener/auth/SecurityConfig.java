package io.github.vineetsaharan.shortener.auth;

import tools.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.vineetsaharan.shortener.common.Problems;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.slf4j.Logger;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;

/**
 * Stateless token security. The service issues and verifies its own HS256 tokens; CSRF protection is off because
 * there are no cookies or sessions to ride on, only an Authorization header the browser does not add by itself.
 */
@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    private static final int MIN_SECRET_BYTES = 32;

    @Bean
    PasswordEncoder passwordEncoder(ShortenerProperties properties) {
        return new BCryptPasswordEncoder(properties.auth().bcryptStrength());
    }

    @Bean
    SecretKey jwtKey(ShortenerProperties properties) {
        String configured = properties.auth().jwtSecret();
        byte[] bytes;
        if (configured == null || configured.isBlank()) {
            bytes = new byte[MIN_SECRET_BYTES];
            new SecureRandom().nextBytes(bytes);
            log.warn("SHORTENER_JWT_SECRET is not set; using a random per-process key. Tokens will not survive a restart "
                    + "and will not be accepted by other instances.");
        } else {
            bytes = configured.getBytes(StandardCharsets.UTF_8);
            if (bytes.length < MIN_SECRET_BYTES) {
                throw new IllegalStateException("SHORTENER_JWT_SECRET must be at least " + MIN_SECRET_BYTES + " bytes long");
            }
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtKey));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtKey, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ofSeconds(30));
        timestamps.setClock(clock);
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
                timestamps, new JwtIssuerValidator(TokenService.ISSUER));
        decoder.setJwtValidator(validator);
        return decoder;
    }

    /**
     * Operations endpoints (health, metrics) for monitoring. They are served on a separate management port that is
     * not routed publicly, so they need no token there. This chain only matches actuator requests; the same URL
     * on the public port is not an actuator endpoint and is handled, and refused, by the API chain below.
     */
    @Bean
    @Order(1)
    SecurityFilterChain actuatorFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher(EndpointRequest.toAnyEndpoint())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain filterChain(HttpSecurity http, ObjectMapper mapper) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login", "/auth/login/verify").permitAll()
                        .requestMatchers(HttpMethod.POST, "/urls").permitAll()
                        .requestMatchers(HttpMethod.GET, "/urls").authenticated()
                        .requestMatchers(HttpMethod.GET, "/error").permitAll()
                        .requestMatchers(HttpMethod.GET, "/*").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint((request, response, e) -> Problems.write(mapper, response,
                                Problems.of(HttpStatus.UNAUTHORIZED, "Unauthorized", "Authentication is required or the token is invalid.")))
                        .accessDeniedHandler((request, response, e) -> Problems.write(mapper, response,
                                Problems.of(HttpStatus.FORBIDDEN, "Forbidden", "You do not have access to this resource."))))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, e) -> Problems.write(mapper, response,
                                Problems.of(HttpStatus.UNAUTHORIZED, "Unauthorized", "Authentication is required.")))
                        .accessDeniedHandler((request, response, e) -> Problems.write(mapper, response,
                                Problems.of(HttpStatus.FORBIDDEN, "Forbidden", "You do not have access to this resource."))));
        return http.build();
    }
}
