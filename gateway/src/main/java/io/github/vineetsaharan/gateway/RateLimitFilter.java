package io.github.vineetsaharan.gateway;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Limits requests per client address, with a separate budget for each kind of request: sign-in and registration (what password
 * guessing uses), link creation (what costs storage) and everything else (mostly redirects, the hot path). A rejected request is
 * answered here and never reaches the shortener.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class RateLimitFilter implements WebFilter {

    private enum Kind { LOGIN, CREATE, GENERAL }

    private static final long MAX_CLIENTS = 100_000;
    private static final Duration IDLE_EXPIRY = Duration.ofMinutes(10);

    private final GatewaySettings settings;
    private final TokenBucketLimiter limiter;

    RateLimitFilter(GatewaySettings settings, Clock clock) {
        this.settings = settings;
        this.limiter = new TokenBucketLimiter(clock, MAX_CLIENTS, IDLE_EXPIRY);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        Kind kind = classify(exchange.getRequest());
        String key = kind + "|" + clientAddress(exchange.getRequest(), settings.trustForwardedFor());
        TokenBucketLimiter.Decision decision = limiter.tryAcquire(key, limitFor(kind));
        if (decision.allowed()) {
            return chain.filter(exchange);
        }
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(decision.retryAfterSeconds()));
        return Problems.write(exchange, HttpStatus.TOO_MANY_REQUESTS, "Too many requests",
                "Too many requests from this address. Try again in " + decision.retryAfterSeconds() + " seconds.");
    }

    private static Kind classify(ServerHttpRequest request) {
        String path = request.getPath().value();
        if (HttpMethod.POST.equals(request.getMethod())) {
            if (path.startsWith("/auth/")) {
                return Kind.LOGIN;
            }
            if (path.equals("/urls")) {
                return Kind.CREATE;
            }
        }
        return Kind.GENERAL;
    }

    private GatewaySettings.Limit limitFor(Kind kind) {
        return switch (kind) {
            case LOGIN -> settings.rateLimit().login();
            case CREATE -> settings.rateLimit().create();
            case GENERAL -> settings.rateLimit().general();
        };
    }

    /**
     * The address the limit is charged to. The connection's own address cannot be forged. {@code X-Forwarded-For} can, so it is
     * used only when told that one trusted proxy always appends to it, and then only its last entry, which that proxy wrote.
     */
    static String clientAddress(ServerHttpRequest request, boolean trustForwardedFor) {
        if (trustForwardedFor) {
            List<String> forwarded = request.getHeaders().get("X-Forwarded-For");
            if (forwarded != null && !forwarded.isEmpty()) {
                String[] hops = String.join(",", forwarded).split(",");
                String last = hops[hops.length - 1].strip();
                if (!last.isEmpty() && last.length() <= 45) {
                    return last;
                }
            }
        }
        InetSocketAddress remote = request.getRemoteAddress();
        return remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
    }
}
