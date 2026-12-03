package io.github.vineetsaharan.gateway;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Adds the response headers that tell browsers not to guess, frame or cache what the API returns. Anything the shortener set
 * itself is left alone. Transport security (HSTS) belongs to whatever terminates TLS in front of the gateway.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class SecurityHeadersFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getResponse().beforeCommit(() -> {
            HttpHeaders headers = exchange.getResponse().getHeaders();
            headers.putIfAbsent("X-Content-Type-Options", java.util.List.of("nosniff"));
            headers.putIfAbsent("X-Frame-Options", java.util.List.of("DENY"));
            headers.putIfAbsent("Referrer-Policy", java.util.List.of("no-referrer"));
            headers.putIfAbsent(HttpHeaders.CACHE_CONTROL, java.util.List.of("no-store"));
            return Mono.empty();
        });
        return chain.filter(exchange);
    }
}
