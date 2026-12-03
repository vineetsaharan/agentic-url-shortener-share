package io.github.vineetsaharan.shortener.url;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/** Request and response shapes of the URL API; property names are snake_case through the global Jackson setting. */
public final class UrlDtos {

    private UrlDtos() {
    }

    public record CreateUrlRequest(
            @NotBlank @Size(max = 2048) String longUrl,
            @Size(max = 30) String customAlias,
            Instant expirationDate) { }

    public record CreateUrlResponse(String shortUrl, Instant expirationDate) { }

    public record UrlSummary(String shortCode, String longUrl, Instant createdAt, Instant expirationDate, long clickCount) { }
}
