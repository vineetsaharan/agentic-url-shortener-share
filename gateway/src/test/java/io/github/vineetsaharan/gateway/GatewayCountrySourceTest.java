package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/** With a trusted source named (a CDN in front), its country is passed on; anything else the client wrote still is not. */
// The client gives up after 5 seconds by default; the first request through a freshly started gateway on a shared CI runner, with the
// coverage agent attached, can be slower than that without anything being wrong.
@AutoConfigureWebTestClient(timeout = "30s")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.country-source-header=CF-IPCountry",
        "gateway.rate-limit.general.burst=100000"})
class GatewayCountrySourceTest {

    private static FakeShortener shortener;

    @BeforeAll
    static void startShortener() throws IOException {
        if (shortener == null) {
            shortener = new FakeShortener();
        }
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

    @BeforeEach
    void forget() {
        shortener.forget();
    }

    private String countrySeenForRequestWith(String... headers) {
        WebTestClient.RequestHeadersSpec<?> request = client.get().uri("/abc123");
        for (int i = 0; i < headers.length; i += 2) {
            request = request.header(headers[i], headers[i + 1]);
        }
        request.exchange().expectStatus().isFound();
        return shortener.requests().get(0).header("X-Country-Code");
    }

    @Test
    void theTrustedSourcesCountryIsPassedOnInCapitals() {
        assertThat(countrySeenForRequestWith("CF-IPCountry", "de")).isEqualTo("DE");
    }

    @Test
    void aClientCannotOverrideItByAlsoSendingTheShortenersOwnHeader() {
        assertThat(countrySeenForRequestWith("CF-IPCountry", "FR", "X-Country-Code", "KP")).isEqualTo("FR");
    }

    @Test
    void aClientHeaderAloneIsStillDropped() {
        assertThat(countrySeenForRequestWith("X-Country-Code", "KP")).isNull();
    }

    @Test
    void anythingThatIsNotATwoLetterCodeIsIgnored() {
        for (String junk : new String[] {"DEU", "D", "1A", "../", "<script>", ""}) {
            shortener.forget();
            assertThat(countrySeenForRequestWith("CF-IPCountry", junk)).as("source value '%s'", junk).isNull();
        }
    }
}
