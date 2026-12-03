package io.github.vineetsaharan.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** The shortener's own web page: served from the edge, to anyone, and nothing more than that. */
@AutoConfigureWebTestClient(timeout = "30s")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.general.burst=100000",
        "gateway.rate-limit.create.burst=100000",
        "gateway.rate-limit.login.burst=100000"})
class GatewayWebPageTest {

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

    private String body(String path) {
        return client.get().uri(path).exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
    }

    @Test
    void thePageIsServedToAnyoneWithoutATokenAndWithTheStrictPolicy() {
        client.get().uri("/app/").exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith("text/html")
                .expectHeader().valueEquals("Content-Security-Policy", WebPageConfig.CONTENT_SECURITY_POLICY)
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectBody(String.class).value(html -> assertThat(html).contains("<title>URL shortener</title>"));

        assertThat(shortener.requests()).as("the page is the gateway's own; the shortener never sees it").isEmpty();
    }

    @Test
    void theScriptAndTheStyleSheetAreServedWithTheTypesTheBrowserNeeds() {
        client.get().uri("/app/app.js").exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith("text/javascript")
                .expectBody(String.class).value(js -> assertThat(js).contains("/urls").contains("/auth/login"));
        client.get().uri("/app/app.css").exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith("text/css");

        assertThat(shortener.requests()).isEmpty();
    }

    @Test
    void nothingElseUnderThePagesPathIsServed() {
        for (String path : new String[] {"/app/index.html", "/app/app.js.map", "/app/web/app.js", "/app/..%2Fapplication.yml",
                "/app/%2e%2e/application.yml", "/app/other.txt"}) {
            client.get().uri(path).exchange()
                    .expectStatus().value(status -> assertThat(HttpStatusCode.valueOf(status).is2xxSuccessful())
                            .as("%s must not be served", path).isFalse());
        }
        client.post().uri("/app/").exchange()
                .expectStatus().value(status -> assertThat(HttpStatusCode.valueOf(status).is2xxSuccessful()).isFalse());
    }

    @Test
    void theBareAddressLeadsToThePageInsteadOfAnError() {
        client.get().uri("/").exchange()
                .expectStatus().isFound()
                .expectHeader().valueEquals("Location", "/app/");

        assertThat(shortener.requests()).isEmpty();
    }

    @Test
    void theAddressWithoutTheSlashIsAShortCodeLikeAnyOtherThreeLetters() {
        client.get().uri("/app").exchange();

        assertThat(shortener.requests()).extracting(FakeShortener.Seen::path).containsExactly("/app");
    }

    /** The policy forbids inline code, so a page that used any would silently stop working in a browser. This catches it here. */
    @Test
    void thePageIsWrittenToWorkUnderItsOwnPolicy() {
        String html = body("/app/");

        assertThat(Pattern.compile("<script(?![^>]*\\ssrc=)", Pattern.CASE_INSENSITIVE).matcher(html).find())
                .as("every script tag loads a file; none has inline code").isFalse();
        assertThat(Pattern.compile("\\sstyle\\s*=", Pattern.CASE_INSENSITIVE).matcher(html).find()).as("no inline style attributes").isFalse();
        assertThat(Pattern.compile("\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE).matcher(html).find()).as("no inline event handlers").isFalse();
        assertThat(html).doesNotContain("<style");
    }

    /** Everything a user or the server sends is written with textContent. These calls would turn text into markup. */
    @Test
    void theScriptNeverBuildsMarkupFromData() {
        String js = body("/app/app.js");

        assertThat(js).doesNotContain("innerHTML").doesNotContain("outerHTML").doesNotContain("insertAdjacentHTML")
                .doesNotContain("document.write").doesNotContain("eval(").doesNotContain("new Function");
        assertThat(js).as("untrusted text is written with textContent").contains("textContent");
    }
}
