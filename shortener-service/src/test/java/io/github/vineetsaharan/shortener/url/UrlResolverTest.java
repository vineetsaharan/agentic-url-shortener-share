package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import io.github.vineetsaharan.shortener.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class UrlResolverTest {

    private final MutableClock clock = new MutableClock();
    private ShortUrlRepository repository;
    private UrlResolver resolver;

    @BeforeEach
    void setUp() {
        repository = mock(ShortUrlRepository.class);
        ShortenerProperties properties = new ShortenerProperties("http://short.test", new ShortenerProperties.Code(100),
                new ShortenerProperties.Auth("", Duration.ofMinutes(15), 5, Duration.ofMinutes(15), 4),
                new ShortenerProperties.Analytics(100),
                new ShortenerProperties.Cache(1000, Duration.ofMinutes(10), Duration.ofSeconds(30)));
        resolver = new UrlResolver(repository, clock, properties);
    }

    private ShortUrl link(String code, String target, java.time.Instant expiresAt) {
        return new ShortUrl(code, target, null, false, clock.instant(), expiresAt);
    }

    @Test
    void secondLookupIsServedFromTheCacheWithoutTouchingTheDatabase() {
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(link("abc1234", "https://example.com", null)));

        Resolution first = resolver.resolve("abc1234");
        Resolution second = resolver.resolve("abc1234");

        assertThat(first).isEqualTo(Resolution.found("https://example.com"));
        assertThat(second).isEqualTo(first);
        verify(repository, times(1)).findByShortCode("abc1234");
        verifyNoMoreInteractions(repository);
    }

    @Test
    void unknownCodesAreRememberedBrieflySoScansDoNotHammerTheDatabase() {
        when(repository.findByShortCode("nope123")).thenReturn(Optional.empty());

        assertThat(resolver.resolve("nope123").status()).isEqualTo(Resolution.Status.NOT_FOUND);
        assertThat(resolver.resolve("nope123").status()).isEqualTo(Resolution.Status.NOT_FOUND);
        assertThat(resolver.resolve("nope123").status()).isEqualTo(Resolution.Status.NOT_FOUND);

        verify(repository, times(1)).findByShortCode("nope123");
    }

    @Test
    void aCachedLinkStopsBeingServedTheMomentItExpires() {
        when(repository.findByShortCode("soon123")).thenReturn(
                Optional.of(link("soon123", "https://example.com", clock.instant().plusSeconds(60))));

        assertThat(resolver.resolve("soon123").status()).isEqualTo(Resolution.Status.FOUND);
        clock.advance(Duration.ofSeconds(59));
        assertThat(resolver.resolve("soon123").status()).isEqualTo(Resolution.Status.FOUND);
        clock.advance(Duration.ofSeconds(1));
        assertThat(resolver.resolve("soon123").status()).isEqualTo(Resolution.Status.EXPIRED);

        verify(repository, times(1)).findByShortCode("soon123");
    }

    @Test
    void evictingForcesAFreshLookupOfBothFoundAndUnknownCodes() {
        when(repository.findByShortCode("abc1234"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(link("abc1234", "https://example.com/new", null)));

        assertThat(resolver.resolve("abc1234").status()).isEqualTo(Resolution.Status.NOT_FOUND);
        resolver.evict("abc1234");

        assertThat(resolver.resolve("abc1234")).isEqualTo(Resolution.found("https://example.com/new"));
        resolver.evict("abc1234");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.empty());
        assertThat(resolver.resolve("abc1234").status()).isEqualTo(Resolution.Status.NOT_FOUND);
        verify(repository, times(3)).findByShortCode("abc1234");
    }
}
