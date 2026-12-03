package io.github.vineetsaharan.gateway;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Turns away missing, forged, expired or malformed tokens before they reach the shortener. The token is forwarded unchanged and
 * the shortener checks it again, so the gateway being bypassed or wrong never grants access; this is an early, cheap refusal.
 *
 * <ul>
 *   <li>Managing links (listing, deleting, analytics) needs a valid token.</li>
 *   <li>Creating a link works anonymously, but a token that is present must be valid: a bad one is a sign something is wrong,
 *       and silently treating it as anonymous would hide that.</li>
 *   <li>Redirects never carry credentials, so any Authorization header on one is dropped rather than forwarded.</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class JwtAuthFilter implements WebFilter {

    private enum Requirement { NONE, OPTIONAL, REQUIRED }

    private final ReactiveJwtDecoder decoder;

    JwtAuthFilter(ReactiveJwtDecoder decoder) {
        this.decoder = decoder;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getPath().value();
        Requirement requirement = requirementFor(request.getMethod(), path);
        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);

        if (requirement == Requirement.NONE) {
            return isRedirect(request.getMethod(), path) && header != null
                    ? chain.filter(exchange.mutate().request(r -> r.headers(h -> h.remove(HttpHeaders.AUTHORIZATION))).build())
                    : chain.filter(exchange);
        }
        if (header == null) {
            return requirement == Requirement.OPTIONAL ? chain.filter(exchange) : reject(exchange);
        }
        if (header.length() < 8 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return reject(exchange);
        }
        String token = header.substring(7).strip();
        if (token.isEmpty()) {
            return reject(exchange);
        }
        return decoder.decode(token)
                .flatMap(jwt -> chain.filter(exchange))
                .onErrorResume(JwtException.class, invalid -> reject(exchange));
    }

    private static Requirement requirementFor(HttpMethod method, String path) {
        if (path.equals("/urls")) {
            return HttpMethod.POST.equals(method) ? Requirement.OPTIONAL : Requirement.REQUIRED;
        }
        return path.startsWith("/urls/") ? Requirement.REQUIRED : Requirement.NONE;
    }

    private static boolean isRedirect(HttpMethod method, String path) {
        return HttpMethod.GET.equals(method) && path.indexOf('/', 1) < 0 && !path.equals("/urls");
    }

    private static Mono<Void> reject(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return Problems.write(exchange, HttpStatus.UNAUTHORIZED, "Unauthorized", "Authentication is required or the token is invalid.");
    }
}
