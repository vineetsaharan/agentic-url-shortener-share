package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Password rules following NIST SP 800-63B: length matters, composition rules do not. There is no "must contain a
 * digit and a symbol" requirement, any printable character is allowed, and the only content checks are against
 * passwords that are known to be guessed first. The blocklist here is a small stand-in; production should check
 * against a large breached-password corpus.
 */
@Component
public class PasswordPolicy {

    static final int MIN_LENGTH = 12;
    static final int MAX_LENGTH = 128;
    static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_.-]{3,64}$");

    private static final Set<String> COMMON = Set.of(
            "password1234", "passwordpassword", "123456789012", "1234567890123", "qwertyuiop12", "qwertyuiopasdf",
            "iloveyou1234", "letmein12345", "welcome12345", "administrator", "changeme1234", "abcdefghijkl",
            "111111111111", "000000000000", "password!234", "p@ssw0rd1234");

    public void validateUsername(String username) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw ApiException.badRequest("username must be 3 to 64 characters of letters, digits, '.', '_' or '-'.");
        }
    }

    public void validatePassword(String username, String password) {
        if (password == null || password.length() < MIN_LENGTH || password.length() > MAX_LENGTH) {
            throw ApiException.badRequest("password must be " + MIN_LENGTH + " to " + MAX_LENGTH + " characters long.");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower)) {
            throw ApiException.badRequest("password is too common; choose a longer, less predictable one.");
        }
        if (username != null && lower.contains(username.toLowerCase(Locale.ROOT))) {
            throw ApiException.badRequest("password must not contain the username.");
        }
        if (password.chars().distinct().count() < 4) {
            throw ApiException.badRequest("password is too repetitive.");
        }
    }
}
