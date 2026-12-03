package io.github.vineetsaharan.shortener.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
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
            String jwtSecret,
            Duration tokenTtl,
            int maxFailedAttempts,
            Duration lockDuration,
            int bcryptStrength,
            Risk risk,
            Otp otp) {

        /** The constructor Spring binds configuration through; with two constructors it must be named explicitly. */
        @ConstructorBinding
        public Auth(@DefaultValue("") String jwtSecret,
                    @DefaultValue("PT15M") Duration tokenTtl,
                    @DefaultValue("5") int maxFailedAttempts,
                    @DefaultValue("PT15M") Duration lockDuration,
                    @DefaultValue("12") int bcryptStrength,
                    @DefaultValue Risk risk,
                    @DefaultValue Otp otp) {
            this.jwtSecret = jwtSecret;
            this.tokenTtl = tokenTtl;
            this.maxFailedAttempts = maxFailedAttempts;
            this.lockDuration = lockDuration;
            this.bcryptStrength = bcryptStrength;
            this.risk = risk;
            this.otp = otp;
        }

        /** Settings that predate risk-based sign-in keep working; the risk and one-time-code settings take their defaults. */
        public Auth(String jwtSecret, Duration tokenTtl, int maxFailedAttempts, Duration lockDuration, int bcryptStrength) {
            this(jwtSecret, tokenTtl, maxFailedAttempts, lockDuration, bcryptStrength,
                    new Risk(40, 30, 20, 10, 3, 40, 90), new Otp(Duration.ofMinutes(5), 3, 5, ""));
        }
    }

    /**
     * Risk-based sign-in policy as data: how much each signal weighs and where the decision thresholds sit. A score
     * of at least {@code stepUpThreshold} asks for a one-time code; at least {@code denyThreshold} refuses the attempt.
     */
    public record Risk(
            @DefaultValue("40") int newDeviceWeight,
            @DefaultValue("30") int newCountryWeight,
            @DefaultValue("20") int recentFailuresWeight,
            @DefaultValue("10") int noDeviceIdWeight,
            @DefaultValue("3") int recentFailureThreshold,
            @DefaultValue("40") int stepUpThreshold,
            @DefaultValue("90") int denyThreshold) { }

    /**
     * One-time-code challenges.
     *
     * @param maxIssuedPerTenMinutes most challenges one account may be sent in ten minutes, so the channel cannot be flooded
     * @param delivery               how codes are delivered: {@code log} (development only) or a deployment-provided sender;
     *                               with no sender configured the service refuses to start
     */
    public record Otp(
            @DefaultValue("PT5M") Duration ttl,
            @DefaultValue("3") int maxAttempts,
            @DefaultValue("5") int maxIssuedPerTenMinutes,
            @DefaultValue("") String delivery) { }

    public record Analytics(@DefaultValue("10000") int queueCapacity) { }

    public record Cache(
            @DefaultValue("100000") long maximumSize,
            @DefaultValue("PT10M") Duration ttl,
            @DefaultValue("PT30S") Duration negativeTtl) { }
}
