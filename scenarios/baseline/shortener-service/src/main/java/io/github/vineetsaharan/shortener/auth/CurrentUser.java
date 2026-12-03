package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

public final class CurrentUser {

    private CurrentUser() {
    }

    /** The authenticated user's id, or null for an anonymous caller. */
    public static Long idOrNull(Jwt jwt) {
        return jwt == null ? null : Long.valueOf(jwt.getSubject());
    }

    public static Long requireId(Jwt jwt) {
        if (jwt == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Unauthorized", "Authentication is required.");
        }
        return Long.valueOf(jwt.getSubject());
    }
}
