package io.github.vineetsaharan.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Gives every request a correlation id, forwards it to the shortener and echoes it to the caller. An id the caller supplies is
 * reused only if it looks harmless (the same rule the shortener applies), so it cannot be used to inject headers or log lines.
 * Also writes the one access-log line per request that carries the id, the status and the time taken.
 *
 * <p>This is a {@link WebFilter}, not a gateway filter, because gateway filters only run for requests that match a route:
 * a flood of requests for paths that do not exist must be counted, limited and traceable too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter implements WebFilter {

    static final String HEADER = "X-Correlation-Id";
    static final String ATTRIBUTE = "gateway.correlationId";
    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");
    private static final Logger LOG = LoggerFactory.getLogger(CorrelationIdFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String supplied = exchange.getRequest().getHeaders().getFirst(HEADER);
        String id = supplied != null && SAFE.matcher(supplied).matches() ? supplied : UUID.randomUUID().toString();
        exchange.getAttributes().put(ATTRIBUTE, id);
        exchange.getResponse().getHeaders().set(HEADER, id);
        // The shortener echoes the id too, and the proxied headers are added after this point. Setting it once more just
        // before the response commits leaves exactly one value, whichever side wrote last.
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(HEADER, id);
            return Mono.empty();
        });
        long started = System.nanoTime();
        ServerWebExchange forwarded = exchange.mutate().request(request -> request.headers(headers -> headers.set(HEADER, id))).build();
        return chain.filter(forwarded).doFinally(signal -> log(exchange, id, started));
    }

    private static void log(ServerWebExchange exchange, String id, long startedNanos) {
        HttpStatusCode status = exchange.getResponse().getStatusCode();
        int code = status == null ? 0 : status.value();
        long millis = (System.nanoTime() - startedNanos) / 1_000_000;
        // The path only: query strings can carry secrets, and a short code is not one.
        var event = code >= 500 || code == 429 || code == 401 ? LOG.atWarn() : LOG.atDebug();
        event.addKeyValue("correlationId", id)
                .addKeyValue("method", String.valueOf(exchange.getRequest().getMethod()))
                .addKeyValue("path", exchange.getRequest().getPath().value())
                .addKeyValue("status", code)
                .addKeyValue("millis", millis)
                .log("request completed");
    }
}
