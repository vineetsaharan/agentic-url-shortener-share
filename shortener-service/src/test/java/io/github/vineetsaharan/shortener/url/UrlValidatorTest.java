package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.common.ApiException;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import io.github.vineetsaharan.shortener.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UrlValidatorTest {

    private final MutableClock clock = new MutableClock();
    private final UrlValidator validator = new UrlValidator(new ShortenerProperties("http://short.test",
            new ShortenerProperties.Code(100),
            new ShortenerProperties.Auth("", Duration.ofMinutes(15), 5, Duration.ofMinutes(15), 4),
            new ShortenerProperties.Analytics(100),
            new ShortenerProperties.Cache(100, Duration.ofMinutes(1), Duration.ofSeconds(1))), clock);

    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.example.com/some/very/long/url",
            "http://example.com",
            "HTTPS://Example.COM/Path?query=1&b=2#fragment",
            "https://example.com:8443/a/b",
            "  https://example.com/padded  "})
    void acceptsOrdinaryWebUrls(String url) {
        assertThat(validator.validateLongUrl(url)).startsWith("http").doesNotContain(" ");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            "not a url",
            "ftp://example.com/file",
            "javascript:alert(1)",
            "data:text/html;base64,PHNjcmlwdD4=",
            "file:///etc/passwd",
            "//example.com/no-scheme",
            "https://",
            "https://user:secret@example.com/",
            "https://user@example.com/",
            "http://short.test/abc1234",
            "http://SHORT.test/loop"})
    void rejectsUnsafeOrMalformedUrls(String url) {
        assertThatThrownBy(() -> validator.validateLongUrl(url)).isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsUrlsLongerThanTheLimit() {
        String tooLong = "https://example.com/" + "a".repeat(UrlValidator.MAX_URL_LENGTH);

        assertThatThrownBy(() -> validator.validateLongUrl(tooLong))
                .isInstanceOf(ApiException.class).hasMessageContaining("at most 2048");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "My-Alias_01", "ZZZ"})
    void acceptsWellFormedAliases(String alias) {
        validator.validateAlias(alias);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "has space", "semi;colon", "slash/inside", "dot.dot", "ünïcode", "<script>"})
    void rejectsMalformedAliases(String alias) {
        assertThatThrownBy(() -> validator.validateAlias(alias)).isInstanceOf(ApiException.class);
    }

    @Test
    void aliasLengthLimitIsThirtyCharacters() {
        validator.validateAlias("a".repeat(30));

        assertThatThrownBy(() -> validator.validateAlias("a".repeat(31))).isInstanceOf(ApiException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"urls", "Urls", "AUTH", "actuator", "admin", "login"})
    void rejectsAliasesThatWouldShadowServicePaths(String alias) {
        assertThatThrownBy(() -> validator.validateAlias(alias))
                .isInstanceOf(ApiException.class).hasMessageContaining("reserved");
    }

    @Test
    void expiryMustBeStrictlyInTheFuture() {
        validator.validateExpiry(clock.instant().plusSeconds(1));

        assertThatThrownBy(() -> validator.validateExpiry(clock.instant())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validateExpiry(clock.instant().minusSeconds(1))).isInstanceOf(ApiException.class);
    }
}
