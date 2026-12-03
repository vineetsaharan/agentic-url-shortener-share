package io.github.vineetsaharan.shortener.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties(prefix = "shortener")
public record ShortenerProperties(
        @DefaultValue("http://localhost:8080") String baseUrl,
        @DefaultValue Code code,
        @DefaultValue Auth auth,
        @DefaultValue Analytics analytics,
        @DefaultValue Cache cache) {

    public record Code(@DefaultValue("100") int blockSize) { }

    public record Auth(
            @DefaultValue("") String jwtSecret,
            @DefaultValue("PT15M") Duration tokenTtl,
            @DefaultValue("5") int maxFailedAttempts,
            @DefaultValue("PT15M") Duration lockDuration,
            @DefaultValue("12") int bcryptStrength) { }

    public record Analytics(@DefaultValue("10000") int queueCapacity) { }

    public record Cache(
            @DefaultValue("100000") long maximumSize,
            @DefaultValue("PT10M") Duration ttl,
            @DefaultValue("PT30S") Duration negativeTtl) { }
}
