package io.github.vineetsaharan.shortener.url;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * The redirect hot path. A hit costs one in-process cache lookup and a clock comparison; only a miss reaches the
 * database. Two caches:
 * <ul>
 *   <li>found links, kept with their expiry so an expired link is never served from cache;</li>
 *   <li>unknown codes, for a short time, so scans for random codes cannot turn every request into a query.</li>
 * </ul>
 * The caches are per instance. Deleting a link evicts it on the instance that handled the delete; other instances
 * keep serving it until the entry expires (at most {@code shortener.cache.ttl}). That is the deliberate
 * availability-over-consistency trade-off: a deleted link may keep working for up to ten minutes elsewhere.
 */
@Component
public class UrlResolver {

    private record Entry(String longUrl, Instant expiresAt) { }

    private final ShortUrlRepository repository;
    private final Clock clock;
    private final Cache<String, Entry> found;
    private final Cache<String, Boolean> unknown;

    public UrlResolver(ShortUrlRepository repository, Clock clock, ShortenerProperties properties) {
        this.repository = repository;
        this.clock = clock;
        this.found = Caffeine.newBuilder()
                .maximumSize(properties.cache().maximumSize())
                .expireAfterWrite(properties.cache().ttl())
                .build();
        this.unknown = Caffeine.newBuilder()
                .maximumSize(properties.cache().maximumSize())
                .expireAfterWrite(properties.cache().negativeTtl())
                .build();
    }

    public Resolution resolve(String shortCode) {
        Entry cached = found.getIfPresent(shortCode);
        if (cached != null) {
            return toResolution(cached);
        }
        if (unknown.getIfPresent(shortCode) != null) {
            return Resolution.NOT_FOUND;
        }
        Optional<ShortUrl> loaded = repository.findByShortCode(shortCode);
        if (loaded.isEmpty()) {
            unknown.put(shortCode, Boolean.TRUE);
            return Resolution.NOT_FOUND;
        }
        Entry entry = new Entry(loaded.get().getLongUrl(), loaded.get().getExpiresAt());
        found.put(shortCode, entry);
        return toResolution(entry);
    }

    /** Called after a link is created (clears a cached "unknown") or deleted (clears the cached target). */
    public void evict(String shortCode) {
        found.invalidate(shortCode);
        unknown.invalidate(shortCode);
    }

    private Resolution toResolution(Entry entry) {
        if (entry.expiresAt() != null && !clock.instant().isBefore(entry.expiresAt())) {
            return Resolution.EXPIRED;
        }
        return Resolution.found(entry.longUrl());
    }
}
