package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

/** What gets forwarded, what is turned away at the edge, and what the caller is told. Limits are set high enough not to matter. */
// The client gives up after 5 seconds by default; the first request through a freshly started gateway on a shared CI runner, with the
// coverage agent attached, can be slower than that without anything being wrong.
@AutoConfigureWebTestClient(timeout = "30s")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.general.burst=100000",
        "gateway.rate-limit.create.burst=100000",
        "gateway.rate-limit.login.burst=100000"})
class GatewayRoutingTest {

    private static FakeShortener shortener;

    @BeforeAll
    static void startShortener() throws IOException {
        shortener = new FakeShortener();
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
    void forgetEarlierRequests() {
        shortener.forget();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    @Test
    void spellingTheLinkListDifferentlyStillNeedsATokenAtTheEdge(@LocalServerPort int port) {
        for (String spelling : new String[] {"/%75rls", "/%75rls/abc123/analytics", "/urls;x=1"}) {
            client.get().uri(URI.create("http://localhost:" + port + spelling)).exchange().expectStatus().isUnauthorized();
        }

        assertThat(shortener.requests()).isEmpty();
    }

    // ------------------------------------------------------------ routing

    @Test
    void aRedirectIsForwardedAndNotFollowed() {
        client.get().uri("/abc123").exchange()
                .expectStatus().isFound()
                .expectHeader().valueEquals("Location", "https://example.com/some/very/long/url");

        assertThat(shortener.requests()).extracting(FakeShortener.Seen::path).containsExactly("/abc123");
    }

    @Test
    void thingsThatCannotBeShortCodesNeverReachTheShortener() {
        for (String path : new String[] {"/ab", "/favicon.ico", "/a/b/c", "/" + "x".repeat(31), "/not%20a%20code", "/robots.txt"}) {
            client.get().uri(path).exchange().expectStatus().isNotFound();
        }
        assertThat(shortener.requests()).isEmpty();
    }

    @Test
    void onlyReadingARedirectIsAllowed() {
        client.delete().uri("/abc123").exchange().expectStatus().isNotFound();
        client.post().uri("/abc123").exchange().expectStatus().isNotFound();
        client.put().uri("/abc123").exchange().expectStatus().isNotFound();
        assertThat(shortener.requests()).isEmpty();
    }

    @Test
    void creatingALinkWorksWithoutAnAccount() {
        client.post().uri("/urls").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"long_url\":\"https://example.com/x\"}").exchange()
                .expectStatus().isCreated()
                .expectBody().jsonPath("$.short_url").isEqualTo("http://short.ly/abc123");

        assertThat(shortener.requests().get(0).header("Authorization")).isNull();
    }

    @Test
    void signInIsForwardedWithoutAToken() {
        client.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isOk();
        client.get().uri("/auth/login").exchange().expectStatus().isNotFound();
        assertThat(shortener.requests()).extracting(FakeShortener.Seen::method).containsExactly("POST");
    }

    @Test
    void actuatorAndOtherPathsAreNotExposed() {
        client.get().uri("/actuator/health").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/prometheus").exchange().expectStatus().isNotFound();
        client.get().uri("/admin/anything").exchange().expectStatus().isNotFound();
        assertThat(shortener.requests()).isEmpty();
    }

    // ------------------------------------------------------------ tokens

    @Test
    void managingLinksNeedsAValidToken() {
        for (String path : new String[] {"/urls", "/urls/abc123/analytics"}) {
            client.get().uri(path).exchange().expectStatus().isUnauthorized();
        }
        client.delete().uri("/urls/abc123").exchange().expectStatus().isUnauthorized();
        assertThat(shortener.requests()).as("a request without a token never reaches the shortener").isEmpty();

        client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, bearer(Tokens.valid())).exchange().expectStatus().isOk();
        client.get().uri("/urls/abc123/analytics").header(HttpHeaders.AUTHORIZATION, bearer(Tokens.valid())).exchange().expectStatus().isOk();
        client.delete().uri("/urls/abc123").header(HttpHeaders.AUTHORIZATION, bearer(Tokens.valid())).exchange().expectStatus().isNoContent();
    }

    @Test
    void everyKindOfBadTokenIsRefusedAtTheEdge() {
        String[] bad = {Tokens.expired(), Tokens.signedWithAnotherSecret(), Tokens.fromAnotherIssuer(), Tokens.unsigned(),
                "not.a.jwt", "x", "a.b.c"};
        for (String token : bad) {
            client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus().isUnauthorized();
        }
        client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, "Basic YWxpY2U6cGFzcw==").exchange().expectStatus().isUnauthorized();
        client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, "Bearer ").exchange().expectStatus().isUnauthorized();
        client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, Tokens.valid()).exchange().expectStatus().isUnauthorized();
        assertThat(shortener.requests()).isEmpty();
    }

    @Test
    void aRefusalIsAProblemThatNamesNothingAndTellsTheClientToAuthenticate() {
        EntityExchangeResult<byte[]> result = client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, bearer(Tokens.expired()))
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectHeader().contentTypeCompatibleWith("application/problem+json")
                .expectBody().jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.correlation_id").isNotEmpty().returnResult();

        String body = new String(result.getResponseBody());
        assertThat(body).doesNotContain("expired").doesNotContain("signature").doesNotContain("alice").doesNotContain("127.0.0.1");
    }

    @Test
    void aTokenIsForwardedUnchangedSoTheShortenerCanCheckItAgain() {
        String header = bearer(Tokens.valid());

        client.get().uri("/urls").header(HttpHeaders.AUTHORIZATION, header).exchange().expectStatus().isOk();

        assertThat(shortener.requests().get(0).header("Authorization")).isEqualTo(header);
    }

    @Test
    void aTokenThatIsPresentOnCreateMustBeValidButNoneIsFine() {
        client.post().uri("/urls").header(HttpHeaders.AUTHORIZATION, bearer(Tokens.expired()))
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isUnauthorized();
        assertThat(shortener.requests()).isEmpty();

        client.post().uri("/urls").header(HttpHeaders.AUTHORIZATION, bearer(Tokens.valid()))
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isCreated();
        assertThat(shortener.requests()).hasSize(1);
    }

    @Test
    void aRedirectNeverCarriesCredentialsToTheShortener() {
        client.get().uri("/abc123").header(HttpHeaders.AUTHORIZATION, "Bearer garbage").exchange().expectStatus().isFound();

        assertThat(shortener.requests().get(0).header("Authorization")).isNull();
    }

    // ------------------------------------------------------------ headers the shortener trusts

    @Test
    void aCountryTheClientClaimsNeverReachesTheShortener() {
        client.get().uri("/abc123").header("X-Country-Code", "KP").exchange().expectStatus().isFound();
        client.post().uri("/auth/login").header("X-Country-Code", "KP").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();

        assertThat(shortener.requests()).hasSize(2)
                .allSatisfy(seen -> assertThat(seen.header("X-Country-Code")).as("the gateway has no trusted country source").isNull());
    }

    // ------------------------------------------------------------ correlation and headers

    @Test
    void everyRequestGetsACorrelationIdThatIsForwardedAndEchoed() {
        EntityExchangeResult<byte[]> result = client.get().uri("/abc123").exchange().expectStatus().isFound()
                .expectHeader().exists("X-Correlation-Id").expectBody().returnResult();

        String echoed = result.getResponseHeaders().getFirst("X-Correlation-Id");
        assertThat(echoed).matches("[0-9a-f-]{36}");
        assertThat(shortener.requests().get(0).header("X-Correlation-Id")).isEqualTo(echoed);
    }

    @Test
    void theCorrelationIdAppearsOnceEvenThoughTheShortenerEchoesItToo() {
        EntityExchangeResult<byte[]> result = client.get().uri("/abc123").header("X-Correlation-Id", "trace-12345678").exchange()
                .expectBody().returnResult();

        assertThat(result.getResponseHeaders().get("X-Correlation-Id")).containsExactly("trace-12345678");
    }

    @Test
    void aHarmlessIdFromTheCallerIsKeptAndAHarmfulOneIsReplaced() {
        client.get().uri("/abc123").header("X-Correlation-Id", "trace-12345678").exchange()
                .expectHeader().valueEquals("X-Correlation-Id", "trace-12345678");
        assertThat(shortener.requests().get(0).header("X-Correlation-Id")).isEqualTo("trace-12345678");

        for (String harmful : new String[] {"short", "has spaces in it!", "x".repeat(65), "<script>alert(1)</script>"}) {
            EntityExchangeResult<byte[]> result = client.get().uri("/abc123").header("X-Correlation-Id", harmful).exchange()
                    .expectBody().returnResult();
            assertThat(result.getResponseHeaders().getFirst("X-Correlation-Id")).isNotEqualTo(harmful).matches("[0-9a-f-]{36}");
        }
    }

    @Test
    void errorsTheGatewayMakesCarryTheCorrelationIdToo() {
        EntityExchangeResult<byte[]> result = client.get().uri("/definitely/not/here").header("X-Correlation-Id", "trace-abcdefgh")
                .exchange().expectStatus().isNotFound().expectBody().jsonPath("$.correlation_id").isEqualTo("trace-abcdefgh").returnResult();

        assertThat(result.getResponseHeaders().getFirst("X-Correlation-Id")).isEqualTo("trace-abcdefgh");
    }

    @Test
    void browsersAreToldNotToGuessFrameOrCacheAndTheShortenersOwnHeadersWin() {
        client.get().uri("/abc123").exchange()
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer")
                .expectHeader().valueEquals("Cache-Control", "private, max-age=0");

        client.get().uri("/nothing-here").exchange().expectStatus().isNotFound()
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("Cache-Control", "no-store");
    }

    @Test
    void anUnroutedPathGetsAProblemWithNoInternals() {
        EntityExchangeResult<byte[]> result = client.get().uri("/a/b/c").exchange().expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith("application/problem+json").expectBody().returnResult();

        assertThat(new String(result.getResponseBody())).doesNotContain("Exception").doesNotContain("127.0.0.1")
                .doesNotContain("org.springframework").doesNotContain("trace");
    }
}
