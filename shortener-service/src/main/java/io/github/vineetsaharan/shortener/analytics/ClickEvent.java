package io.github.vineetsaharan.shortener.analytics;

import java.time.Instant;

/**
 * One recorded click. Deliberately holds no IP address and no user agent: analytics needs only coarse
 * country and the referring site, and storing less personal data is both safer and simpler to justify.
 *
 * @param country      ISO 3166-1 alpha-2 code, or "ZZ" when unknown
 * @param referrerHost host of the Referer header, or null
 */
public record ClickEvent(String shortCode, Instant clickedAt, String country, String referrerHost) {
}
