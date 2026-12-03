package io.github.vineetsaharan.shortener.auth;

import java.time.Instant;

/**
 * What is known about where a sign-in attempt came from. Both fields are optional and come from request headers set by
 * the client (device id) and the edge (country); neither is proof of anything, which is why they only feed a score.
 *
 * @param deviceId a validated client-chosen identifier, or null
 * @param country  ISO country code, or "ZZ" when unknown
 */
public record LoginContext(String deviceId, String country, Instant at) {

    public static final String UNKNOWN_COUNTRY = "ZZ";

    public boolean hasDevice() {
        return deviceId != null && !deviceId.isBlank();
    }

    public boolean countryKnown() {
        return country != null && !country.isBlank() && !UNKNOWN_COUNTRY.equals(country);
    }
}
