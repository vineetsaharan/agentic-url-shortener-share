package io.github.vineetsaharan.shortener.analytics;

import jakarta.servlet.http.HttpServletRequest;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Extracts the little we keep about a click. Country comes from a header set by the edge (CDN or gateway), so the
 * service never needs, stores or processes the client's IP address. Unknown or malformed values become "ZZ".
 */
public final class ClientInfo {

    public static final String COUNTRY_HEADER = "X-Country-Code";
    public static final String UNKNOWN_COUNTRY = "ZZ";
    private static final Pattern COUNTRY = Pattern.compile("^[A-Za-z]{2}$");
    private static final int MAX_HOST_LENGTH = 255;

    private ClientInfo() {
    }

    public static String country(HttpServletRequest request) {
        String value = request.getHeader(COUNTRY_HEADER);
        return value != null && COUNTRY.matcher(value.strip()).matches()
                ? value.strip().toUpperCase(Locale.ROOT)
                : UNKNOWN_COUNTRY;
    }

    /** Host of the Referer header, or null if absent or unparseable. Path and query are discarded on purpose. */
    public static String referrerHost(HttpServletRequest request) {
        String referer = request.getHeader("Referer");
        if (referer == null || referer.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(referer.strip()).getHost();
            if (host == null || host.isBlank()) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            return host.length() > MAX_HOST_LENGTH ? host.substring(0, MAX_HOST_LENGTH) : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
