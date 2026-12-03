package io.github.vineetsaharan.gateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * The shortener's own small web page, served at {@code /app/}: shorten a link, sign in, see your links and their clicks.
 *
 * <p>It is exactly three files and exactly three routes (plus a redirect from the bare address), not a general static folder, so
 * nothing else under the page's directory can be fetched. It lives at {@code /app/} with the slash on purpose: {@code /app} is three letters and would be taken for a short code.
 * The page calls the same API as everything else, from the same address, so it needs no extra cross-origin permissions.
 */
@Configuration
class WebPageConfig {

    /**
     * What the browser may load and do on the page: its own script and style files, requests back to this address only, and nothing
     * else (no inline code, no frames, no other origins). The page is written to work under this, and a test keeps it that way.
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
            + "img-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";

    @Bean
    RouterFunction<ServerResponse> webPage() {
        return RouterFunctions.route()
                // The bare address is the front door: anyone who types it should land on the page, not on an error.
                .GET("/", request -> ServerResponse.status(HttpStatus.FOUND).location(URI.create("/app/")).build())
                .GET("/app/", request -> file("web/index.html", "text/html"))
                .GET("/app/app.js", request -> file("web/app.js", "text/javascript"))
                .GET("/app/app.css", request -> file("web/app.css", "text/css"))
                .build();
    }

    private static Mono<ServerResponse> file(String resource, String type) {
        return ServerResponse.ok()
                .contentType(new MediaType(MediaType.parseMediaType(type), StandardCharsets.UTF_8))
                .header("Content-Security-Policy", CONTENT_SECURITY_POLICY)
                .body(BodyInserters.fromResource(new ClassPathResource(resource)));
    }
}
