package io.github.vineetsaharan.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param shortenerUrl       where the shortener listens; the only upstream this gateway knows
 * @param trustForwardedFor  true only when exactly one trusted proxy sits in front and always appends the address it saw.
 *                           The last entry of {@code X-Forwarded-For} is then the real client; the earlier ones are whatever
 *                           the client claimed. Left false, the connection's own address is used.
 * @param countrySourceHeader the header a trusted CDN or load balancer in front sets with the visitor's country (for example
 *                           {@code CF-IPCountry}). Empty means no trusted source, and the shortener then sees an unknown country.
 *                           The shortener's own {@code X-Country-Code} header is never taken from the client either way.
 */
@ConfigurationProperties("gateway")
public record GatewaySettings(
        @DefaultValue("http://localhost:8080") String shortenerUrl,
        @DefaultValue Jwt jwt,
        @DefaultValue RateLimits rateLimit,
        @DefaultValue("false") boolean trustForwardedFor,
        @DefaultValue("") String countrySourceHeader) {

    /**
     * @param secret the shortener's signing secret (the same {@code SHORTENER_JWT_SECRET}), at least 32 bytes. The gateway
     *               refuses to start without it: a gateway that cannot check tokens must not pretend to.
     */
    public record Jwt(@DefaultValue("") String secret, @DefaultValue("shortener-service") String issuer) { }

    /** A token bucket: up to {@code burst} requests at once, refilled at {@code perSecond}. */
    public record Limit(int burst, double perSecond) {

        public Limit {
            if (burst < 1 || perSecond <= 0) {
                throw new IllegalArgumentException("A rate limit needs a burst of at least 1 and a positive refill rate");
            }
        }
    }

    /**
     * Separate budgets because the risks differ: redirects are the hot path and cheap, creating links costs storage, and
     * sign-in attempts are what an attacker guesses passwords with.
     */
    public record RateLimits(Limit general, Limit create, Limit login) { }
}
