package io.github.vineetsaharan.shortener;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Operations endpoints must be reachable by monitoring on the management port without a token, and must not be
 * served on the public port at all. Needs real listeners, so this test starts the server on random ports.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // Tests switch metric export off by default; turn the Prometheus endpoint on to check it is reachable.
        properties = {"management.server.port=0", "management.prometheus.metrics.export.enabled=true"})
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class ManagementPortTest {

    @LocalServerPort
    int publicPort;
    @LocalManagementPort
    int managementPort;
    @Autowired
    TestRestTemplate http;

    @Test
    void healthAndMetricsAreServedOnTheManagementPortWithoutAToken() {
        ResponseEntity<String> health = http.getForEntity("http://localhost:" + managementPort + "/actuator/health", String.class);
        ResponseEntity<String> prometheus = http.getForEntity("http://localhost:" + managementPort + "/actuator/prometheus", String.class);

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("\"status\":\"UP\"");
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getBody()).contains("shortener_urls_shortened_total").contains("shortener_clicks_queue_size")
                .contains("shortener_clicks_dropped_total");
    }

    @Test
    void theSamePathsAreNotAvailableOnThePublicPort() {
        assertThat(publicPort).isNotEqualTo(managementPort);

        ResponseEntity<String> health = http.getForEntity("http://localhost:" + publicPort + "/actuator/health", String.class);
        ResponseEntity<String> prometheus = http.getForEntity("http://localhost:" + publicPort + "/actuator/prometheus", String.class);

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aRealServerAnswersTheRedirectWith302AndTheOriginalLocation() throws Exception {
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER).build();
        String base = "http://localhost:" + publicPort;
        java.net.http.HttpResponse<String> created = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/urls"))
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                        "{\"long_url\":\"https://www.example.com/real/server\",\"custom_alias\":\"real-server-302\"}")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());

        java.net.http.HttpResponse<String> redirect = client.send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/real-server-302")).GET().build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(redirect.statusCode()).isEqualTo(302);
        assertThat(redirect.headers().firstValue("Location")).contains("https://www.example.com/real/server");
        assertThat(redirect.headers().firstValue("Cache-Control")).contains("private, no-cache");
    }

    @Test
    void theRedirectPathRespondsOnThePublicPortAsARealServer() {
        ResponseEntity<String> missing = http.getForEntity("http://localhost:" + publicPort + "/nope1234", String.class);

        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getHeaders().getContentType().toString()).contains("application/problem+json");
        assertThat(missing.getHeaders().getFirst("X-Correlation-Id")).isNotBlank();
    }
}
