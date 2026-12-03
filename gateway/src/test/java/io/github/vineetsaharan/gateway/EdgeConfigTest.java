package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EdgeConfigTest {

    @Test
    void theGatewayRefusesToStartWithoutTheShortenersSecret() {
        assertThatThrownBy(() -> EdgeConfig.decoder(new GatewaySettings.Jwt("", "shortener-service"), Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("SHORTENER_JWT_SECRET");
        assertThatThrownBy(() -> EdgeConfig.decoder(new GatewaySettings.Jwt(null, "shortener-service"), Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> EdgeConfig.decoder(new GatewaySettings.Jwt("too-short", "shortener-service"), Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("32 bytes");
    }

    @Test
    void theDecoderAcceptsTokensTheShortenerWouldIssue() {
        ReactiveJwtDecoder decoder = EdgeConfig.decoder(new GatewaySettings.Jwt(Tokens.SECRET, Tokens.ISSUER), Clock.systemUTC());

        assertThat(decoder.decode(Tokens.valid()).block().getSubject()).isEqualTo("alice");
        assertThatThrownBy(() -> decoder.decode(Tokens.expired()).block()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> decoder.decode(Tokens.unsigned()).block()).isInstanceOf(RuntimeException.class);
    }

    // ------------------------------------------------------------ which address a request is charged to

    private static MockServerHttpRequest request(String forwardedFor) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get("/abc123")
                .remoteAddress(new java.net.InetSocketAddress("203.0.113.9", 4444));
        if (forwardedFor != null) {
            builder.header("X-Forwarded-For", forwardedFor);
        }
        return builder.build();
    }

    @Test
    void withoutATrustedProxyTheConnectionAddressIsUsedAndTheHeaderIsIgnored() {
        assertThat(RateLimitFilter.clientAddress(request("1.2.3.4"), false)).isEqualTo("203.0.113.9");
    }

    @Test
    void behindATrustedProxyOnlyTheLastEntryIsBelieved() {
        assertThat(RateLimitFilter.clientAddress(request("6.6.6.6, 7.7.7.7, 198.51.100.4"), true)).isEqualTo("198.51.100.4");
        assertThat(RateLimitFilter.clientAddress(request("198.51.100.4"), true)).isEqualTo("198.51.100.4");
    }

    @Test
    void anAbsentOrNonsenseHeaderFallsBackToTheConnectionAddress() {
        assertThat(RateLimitFilter.clientAddress(request(null), true)).isEqualTo("203.0.113.9");
        assertThat(RateLimitFilter.clientAddress(request(" , "), true)).isEqualTo("203.0.113.9");
        assertThat(RateLimitFilter.clientAddress(request("x".repeat(500)), true)).isEqualTo("203.0.113.9");
    }
}
