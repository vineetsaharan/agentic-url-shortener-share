package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

/** Tiny budgets so the limits can be reached; each test uses its own client address so the budgets never leak between tests. */
// The client gives up after 5 seconds by default; the first request through a freshly started gateway on a shared CI runner, with the
// coverage agent attached, can be slower than that without anything being wrong.
@AutoConfigureWebTestClient(timeout = "30s")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.trust-forwarded-for=true",
        "gateway.rate-limit.general.burst=3", "gateway.rate-limit.general.per-second=0.001",
        "gateway.rate-limit.create.burst=2", "gateway.rate-limit.create.per-second=0.001",
        "gateway.rate-limit.login.burst=2", "gateway.rate-limit.login.per-second=0.001"})
class GatewayRateLimitTest {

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

    @LocalServerPort
    int port;

    private static String newClient() {
        return "10." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250);
    }

    private WebTestClient.ResponseSpec redirect(String from) {
        return client.get().uri("/abc123").header("X-Forwarded-For", from).exchange();
    }

    @Test
    void aClientThatSpendsItsBudgetIsToldHowLongToWait() {
        String me = newClient();
        for (int i = 0; i < 3; i++) {
            redirect(me).expectStatus().isFound();
        }

        EntityExchangeResult<byte[]> refused = redirect(me).expectStatus().isEqualTo(429)
                .expectHeader().contentTypeCompatibleWith("application/problem+json")
                .expectBody().jsonPath("$.status").isEqualTo(429).jsonPath("$.correlation_id").isNotEmpty().returnResult();

        long retryAfter = Long.parseLong(refused.getResponseHeaders().getFirst("Retry-After"));
        assertThat(retryAfter).isGreaterThanOrEqualTo(1);
        assertThat(refused.getResponseHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void oneClientRunningOutDoesNotAffectAnother() {
        String noisy = newClient();
        String quiet = newClient();
        for (int i = 0; i < 4; i++) {
            redirect(noisy);
        }

        redirect(noisy).expectStatus().isEqualTo(429);
        redirect(quiet).expectStatus().isFound();
    }

    @Test
    void forgedEarlierEntriesInForwardedForDoNotBuyAFreshBudget() {
        String real = newClient();
        for (int i = 0; i < 3; i++) {
            client.get().uri("/abc123").header("X-Forwarded-For", "1.2.3." + i + ", " + real).exchange().expectStatus().isFound();
        }

        client.get().uri("/abc123").header("X-Forwarded-For", "9.9.9.9, " + real).exchange().expectStatus().isEqualTo(429);
    }

    @Test
    void signInHasItsOwnStricterBudgetThatDoesNotUseUpTheRedirectBudget() {
        String me = newClient();
        for (int i = 0; i < 2; i++) {
            login(me).expectStatus().isOk();
        }

        login(me).expectStatus().isEqualTo(429);
        redirect(me).expectStatus().isFound();
    }

    @Test
    void creatingLinksHasItsOwnBudget() {
        String me = newClient();
        for (int i = 0; i < 2; i++) {
            create(me).expectStatus().isCreated();
        }

        create(me).expectStatus().isEqualTo(429);
        login(me).expectStatus().isOk();
    }

    /** The router decodes an address before matching it, so the limit has to be chosen from the same reading of it. */
    @Test
    void spellingASignInAddressDifferentlyDoesNotBuyALooserLimit() {
        String me = newClient();
        for (int i = 0; i < 2; i++) {
            login(me).expectStatus().isOk();
        }

        for (String spelling : new String[] {"/%61uth/login", "/auth/%6Cogin", "/auth;x=1/login"}) {
            post(spelling, me).expectStatus().isEqualTo(429);
        }
    }

    @Test
    void spellingTheCreateAddressDifferentlyDoesNotBuyALooserLimit() {
        String me = newClient();
        for (int i = 0; i < 2; i++) {
            create(me).expectStatus().isCreated();
        }

        post("/%75rls", me).expectStatus().isEqualTo(429);
    }

    /** Sends the address exactly as written; the client would otherwise encode the percent sign a second time. */
    private WebTestClient.ResponseSpec post(String rawPath, String from) {
        return client.post().uri(URI.create("http://localhost:" + port + rawPath)).header("X-Forwarded-For", from)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }

    @Test
    void aRefusedRequestNeverReachesTheShortener() {
        String me = newClient();
        shortener.forget();
        for (int i = 0; i < 10; i++) {
            redirect(me);
        }

        assertThat(shortener.requests()).as("only the three allowed requests got through").hasSize(3);
    }

    @Test
    void pathsThatDoNotExistCountAgainstTheBudgetToo() {
        String me = newClient();
        for (int i = 0; i < 3; i++) {
            client.get().uri("/wp-login.php").header("X-Forwarded-For", me).exchange().expectStatus().isNotFound();
        }

        client.get().uri("/wp-admin/setup.php").header("X-Forwarded-For", me).exchange().expectStatus().isEqualTo(429);
    }

    private WebTestClient.ResponseSpec login(String from) {
        return client.post().uri("/auth/login").header("X-Forwarded-For", from).contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }

    private WebTestClient.ResponseSpec create(String from) {
        return client.post().uri("/urls").header("X-Forwarded-For", from).contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }
}
