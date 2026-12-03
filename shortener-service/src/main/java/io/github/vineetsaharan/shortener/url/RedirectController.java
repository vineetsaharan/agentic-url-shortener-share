package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.analytics.ClickEvent;
import io.github.vineetsaharan.shortener.analytics.ClickRecorder;
import io.github.vineetsaharan.shortener.analytics.ClientInfo;
import io.github.vineetsaharan.shortener.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Clock;

/**
 * GET /{shortCode} answers 302. 302 rather than 301 because browsers cache a 301 indefinitely, which would hide
 * later clicks from analytics and keep serving a link after it expires or is deleted.
 */
@RestController
public class RedirectController {

    private final UrlResolver resolver;
    private final ClickRecorder clicks;
    private final Clock clock;

    public RedirectController(UrlResolver resolver, ClickRecorder clicks, Clock clock) {
        this.resolver = resolver;
        this.clicks = clicks;
        this.clock = clock;
    }

    @GetMapping("/{shortCode:[A-Za-z0-9_-]{3,30}}")
    public ResponseEntity<Void> redirect(@PathVariable String shortCode, HttpServletRequest request) {
        Resolution resolution = resolver.resolve(shortCode);
        return switch (resolution.status()) {
            case FOUND -> {
                clicks.record(new ClickEvent(shortCode, clock.instant(), ClientInfo.country(request),
                        ClientInfo.referrerHost(request)));
                yield ResponseEntity.status(HttpStatus.FOUND)
                        .location(URI.create(resolution.longUrl()))
                        .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                        .build();
            }
            case EXPIRED -> throw new ApiException(HttpStatus.GONE, "Link expired", "This short URL has expired.");
            case NOT_FOUND -> throw ApiException.notFound("No short URL with code '" + shortCode + "'.");
        };
    }
}
