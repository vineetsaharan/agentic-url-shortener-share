package io.github.vineetsaharan.gateway;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Clock;
import java.time.Duration;

/**
 * A token bucket per key, held in memory. The number of keys is bounded and idle ones expire, so an attacker who rotates
 * addresses cannot grow it without limit.
 *
 * <p>The state is local to one gateway instance, so with several instances the effective limit is the sum. That is the
 * deliberate trade for needing no shared store; a Redis-backed limiter is the upgrade when exactness across instances matters.
 */
final class TokenBucketLimiter {

    /** @param retryAfterSeconds how long until a request would be allowed; 0 when it was */
    record Decision(boolean allowed, long retryAfterSeconds) { }

    private static final class Bucket {
        double tokens;
        long refilledAtMillis;
    }

    private final Cache<String, Bucket> buckets;
    private final Clock clock;

    TokenBucketLimiter(Clock clock, long maximumKeys, Duration idleExpiry) {
        this.clock = clock;
        this.buckets = Caffeine.newBuilder().maximumSize(maximumKeys).expireAfterAccess(idleExpiry).build();
    }

    Decision tryAcquire(String key, GatewaySettings.Limit limit) {
        long now = clock.millis();
        Bucket bucket = buckets.get(key, k -> {
            Bucket fresh = new Bucket();
            fresh.tokens = limit.burst();
            fresh.refilledAtMillis = now;
            return fresh;
        });
        synchronized (bucket) {
            double elapsedSeconds = Math.max(0, now - bucket.refilledAtMillis) / 1000.0;
            bucket.tokens = Math.min(limit.burst(), bucket.tokens + elapsedSeconds * limit.perSecond());
            bucket.refilledAtMillis = now;
            if (bucket.tokens >= 1) {
                bucket.tokens -= 1;
                return new Decision(true, 0);
            }
            long wait = (long) Math.ceil((1 - bucket.tokens) / limit.perSecond());
            return new Decision(false, Math.max(1, wait));
        }
    }

    long trackedKeys() {
        buckets.cleanUp();
        return buckets.estimatedSize();
    }
}
