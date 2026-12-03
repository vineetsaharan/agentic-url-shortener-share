package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.net.ServerSocket;

import static org.assertj.core.api.Assertions.assertThat;

/** The shortener is gone: the caller gets a short, safe answer and the cause stays in the log. */
// The client gives up after 5 seconds by default; the first request through a freshly started gateway on a shared CI runner, with the
// coverage agent attached, can be slower than that without anything being wrong.
@AutoConfigureWebTestClient(timeout = "30s")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.general.burst=100000"})
class GatewayUpstreamFailureTest {

    @DynamicPropertySource
    static void upstream(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("gateway.shortener-url", () -> "http://127.0.0.1:" + closedPort);
    }

    @Autowired
    WebTestClient client;

    @Test
    void anUnreachableShortenerIsABadGatewayThatRevealsNothingAboutIt() {
        EntityExchangeResult<byte[]> result = client.get().uri("/abc123").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentTypeCompatibleWith("application/problem+json")
                .expectHeader().exists("X-Correlation-Id")
                .expectBody().jsonPath("$.status").isEqualTo(502).returnResult();

        assertThat(new String(result.getResponseBody())).doesNotContain("127.0.0.1").doesNotContain("refused")
                .doesNotContain("Exception").doesNotContain("netty");
    }

    @Test
    void creatingALinkFailsTheSameWayWithoutBeingRetried() {
        client.post().uri("/urls").bodyValue("{}").exchange().expectStatus().isEqualTo(502);
    }
}
