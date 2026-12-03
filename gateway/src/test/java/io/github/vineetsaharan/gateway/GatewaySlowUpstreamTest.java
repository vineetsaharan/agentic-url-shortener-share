package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;

/** A shortener that answers too slowly is cut off at the configured limit instead of holding the caller. */
// The client gives up after 5 seconds by default; the first request through a freshly started gateway on a shared CI runner, with the
// coverage agent attached, can be slower than that without anything being wrong.
@AutoConfigureWebTestClient(timeout = "30s")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.gateway.server.webflux.httpclient.response-timeout=300ms",
        "gateway.rate-limit.general.burst=100000"})
class GatewaySlowUpstreamTest {

    private static FakeShortener shortener;

    @BeforeAll
    static void startShortener() throws IOException {
        if (shortener == null) {
            shortener = new FakeShortener();
        }
        shortener.slowDelay(2500);
    }

    @AfterAll
    static void stopShortener() {
        shortener.close();
    }

    @DynamicPropertySource
    static void upstream(DynamicPropertyRegistry registry) throws IOException {
        if (shortener == null) {
            shortener = new FakeShortener();
        }
        registry.add("gateway.shortener-url", shortener::url);
    }

    @Autowired
    WebTestClient client;

    @Test
    void aSlowShortenerBecomesAGatewayTimeout() {
        client.get().uri("/slow").exchange()
                .expectStatus().isEqualTo(504)
                .expectHeader().contentTypeCompatibleWith("application/problem+json")
                .expectBody().jsonPath("$.title").isEqualTo("Gateway timeout");
    }
}
