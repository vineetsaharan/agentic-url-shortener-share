package io.github.vineetsaharan.shortener.analytics;

import io.github.vineetsaharan.shortener.auth.CurrentUser;
import io.github.vineetsaharan.shortener.url.UrlService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class AnalyticsController {

    /** Response of GET /urls/{shortCode}/analytics; snake_case through the global Jackson setting. */
    public record Analytics(String shortCode, long totalClicks, Map<String, Long> clicksByCountry,
                            Map<String, Long> clicksByDay) { }

    private final UrlService urls;
    private final ClickStore clicks;

    public AnalyticsController(UrlService urls, ClickStore clicks) {
        this.urls = urls;
        this.clicks = clicks;
    }

    @GetMapping("/urls/{shortCode}/analytics")
    public Analytics analytics(@PathVariable String shortCode, @AuthenticationPrincipal Jwt jwt) {
        urls.getOwned(shortCode, CurrentUser.requireId(jwt));
        return new Analytics(shortCode, clicks.total(shortCode), clicks.byCountry(shortCode), clicks.byDay(shortCode));
    }
}
