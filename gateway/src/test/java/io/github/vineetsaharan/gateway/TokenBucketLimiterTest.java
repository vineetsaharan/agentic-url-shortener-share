package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenBucketLimiterTest {

    /** A clock the test moves by hand. */
    private static final class ManualClock extends Clock {
        private Instant now = Instant.parse("2026-10-24T12:00:00Z");

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final ManualClock clock = new ManualClock();
    private final TokenBucketLimiter limiter = new TokenBucketLimiter(clock, 1000, Duration.ofMinutes(10));
    private final GatewaySettings.Limit limit = new GatewaySettings.Limit(3, 1.0);

    @Test
    void allowsABurstThenRefuses() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("a", limit).allowed()).isTrue();
        }

        TokenBucketLimiter.Decision refused = limiter.tryAcquire("a", limit);

        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfterSeconds()).isEqualTo(1);
    }

    @Test
    void refillsAtTheConfiguredRateButNeverAboveTheBurst() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("a", limit);
        }

        clock.advance(Duration.ofSeconds(2));
        assertThat(limiter.tryAcquire("a", limit).allowed()).isTrue();
        assertThat(limiter.tryAcquire("a", limit).allowed()).isTrue();
        assertThat(limiter.tryAcquire("a", limit).allowed()).isFalse();

        clock.advance(Duration.ofHours(1));
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("a", limit).allowed()).isTrue();
        }
        assertThat(limiter.tryAcquire("a", limit).allowed()).as("a long idle period does not bank more than the burst").isFalse();
    }

    @Test
    void keysAreIndependent() {
        for (int i = 0; i < 4; i++) {
            limiter.tryAcquire("noisy", limit);
        }

        assertThat(limiter.tryAcquire("noisy", limit).allowed()).isFalse();
        assertThat(limiter.tryAcquire("quiet", limit).allowed()).isTrue();
    }

    @Test
    void theWaitReflectsHowSlowTheRefillIs() {
        GatewaySettings.Limit slow = new GatewaySettings.Limit(1, 0.1);
        limiter.tryAcquire("a", slow);

        assertThat(limiter.tryAcquire("a", slow).retryAfterSeconds()).isEqualTo(10);
        clock.advance(Duration.ofSeconds(4));
        assertThat(limiter.tryAcquire("a", slow).retryAfterSeconds()).isEqualTo(6);
    }

    @Test
    void aClockThatMovesBackwardsNeverMintsTokens() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("a", limit);
        }

        clock.advance(Duration.ofSeconds(-30));

        assertThat(limiter.tryAcquire("a", limit).allowed()).isFalse();
    }

    @Test
    void theNumberOfTrackedKeysIsBounded() {
        TokenBucketLimiter small = new TokenBucketLimiter(clock, 50, Duration.ofMinutes(10));
        for (int i = 0; i < 5000; i++) {
            small.tryAcquire("client-" + i, limit);
        }

        assertThat(small.trackedKeys()).isLessThanOrEqualTo(60);
    }

    @Test
    void aLimitMustAllowAtLeastOneRequestAndRefill() {
        assertThatThrownBy(() -> new GatewaySettings.Limit(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GatewaySettings.Limit(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
