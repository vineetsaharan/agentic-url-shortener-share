package io.github.vineetsaharan.gateway;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Decides which headers the shortener may believe. The shortener reads the visitor's country from {@code X-Country-Code} and uses it
 * for click analytics and for the new-country signal in risk-based sign-in, on the understanding that the edge sets it. So the edge
 * must never pass on a value the client wrote: whatever the client sent is dropped, and the header is set again only from a source the
 * operator has named as trusted (a CDN or load balancer in front of the gateway), and only if it looks like a country code.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
class TrustedHeadersFilter implements WebFilter {

    static final String COUNTRY_HEADER = "X-Country-Code";
    private static final Pattern COUNTRY = Pattern.compile("^[A-Za-z]{2}$");

    private final String countrySource;

    TrustedHeadersFilter(GatewaySettings settings) {
        this.countrySource = settings.countrySourceHeader() == null ? "" : settings.countrySourceHeader().strip();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String claimed = countrySource.isEmpty() ? null : exchange.getRequest().getHeaders().getFirst(countrySource);
        String trusted = claimed != null && COUNTRY.matcher(claimed.strip()).matches() ? claimed.strip().toUpperCase(Locale.ROOT) : null;
        return chain.filter(exchange.mutate().request(request -> request.headers(headers -> {
            headers.remove(COUNTRY_HEADER);
            if (trusted != null) {
                headers.set(COUNTRY_HEADER, trusted);
            }
        })).build());
    }
}
