package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.common.ApiException;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** All input rules for creating a short URL, in one place so they are easy to review and test. */
@Component
public class UrlValidator {

    static final int MAX_URL_LENGTH = 2048;
    static final Pattern ALIAS = Pattern.compile("^[A-Za-z0-9_-]{3,30}$");

    /** Paths the service itself uses, which an alias must never shadow. */
    static final Set<String> RESERVED_ALIASES = Set.of(
            "urls", "auth", "actuator", "error", "admin", "api", "health", "login", "logout", "register",
            "static", "assets", "robots", "swagger", "docs", "metrics", "favicon");

    private final String ownHost;
    private final Clock clock;

    public UrlValidator(ShortenerProperties properties, Clock clock) {
        this.ownHost = URI.create(properties.baseUrl()).getHost();
        this.clock = clock;
    }

    /** Returns the normalised URL, or throws a 400. */
    public String validateLongUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("long_url is required.");
        }
        if (raw.length() > MAX_URL_LENGTH) {
            throw ApiException.badRequest("long_url must be at most " + MAX_URL_LENGTH + " characters.");
        }
        URI uri;
        try {
            uri = new URI(raw.strip());
        } catch (URISyntaxException e) {
            throw ApiException.badRequest("long_url is not a valid URL.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw ApiException.badRequest("long_url must use http or https.");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw ApiException.badRequest("long_url must include a host.");
        }
        if (uri.getUserInfo() != null) {
            throw ApiException.badRequest("long_url must not contain credentials.");
        }
        if (ownHost != null && uri.getHost().equalsIgnoreCase(ownHost)) {
            throw ApiException.badRequest("long_url must not point back at this service.");
        }
        // Schemes are case-insensitive; store them lower-case so equal URLs look equal.
        return scheme + uri.toASCIIString().substring(scheme.length());
    }

    public void validateAlias(String alias) {
        if (!ALIAS.matcher(alias).matches()) {
            throw ApiException.badRequest("custom_alias must be 3 to 30 characters of letters, digits, '-' or '_'.");
        }
        if (RESERVED_ALIASES.contains(alias.toLowerCase(Locale.ROOT))) {
            throw ApiException.badRequest("custom_alias '" + alias + "' is reserved.");
        }
    }

    public void validateExpiry(Instant expiresAt) {
        if (!expiresAt.isAfter(clock.instant())) {
            throw ApiException.badRequest("expiration_date must be in the future.");
        }
    }
}
