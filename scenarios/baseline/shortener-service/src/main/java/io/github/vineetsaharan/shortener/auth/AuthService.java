package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ApiException;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String INVALID_CREDENTIALS = "Invalid username or password.";

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final TokenService tokens;
    private final Clock clock;
    private final ShortenerProperties.Auth settings;
    /** Verified against when the username does not exist, so a missing user costs the same time as a wrong password. */
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder encoder, PasswordPolicy policy, TokenService tokens,
                       Clock clock, ShortenerProperties properties) {
        this.users = users;
        this.encoder = encoder;
        this.policy = policy;
        this.tokens = tokens;
        this.clock = clock;
        this.settings = properties.auth();
        this.dummyHash = encoder.encode("not-a-real-password-for-timing-only");
    }

    public void register(String rawUsername, String password) {
        policy.validateUsername(rawUsername);
        String username = normalise(rawUsername);
        policy.validatePassword(username, password);
        if (users.existsByUsername(username)) {
            throw ApiException.conflict("That username is already taken.");
        }
        try {
            users.saveAndFlush(new User(username, encoder.encode(password), clock.instant()));
        } catch (DataIntegrityViolationException raced) {
            throw ApiException.conflict("That username is already taken.");
        }
        log.info("User registered: {}", username);
    }

    public TokenService.Token login(String rawUsername, String password) {
        String username = normalise(rawUsername == null ? "" : rawUsername);
        Instant now = clock.instant();
        User user = users.findByUsername(username).orElse(null);

        if (user == null) {
            encoder.matches(password == null ? "" : password, dummyHash);
            throw unauthorized();
        }
        if (user.isLockedAt(now)) {
            long seconds = Math.max(1, Duration.between(now, user.getLockedUntil()).toSeconds());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts",
                    "Too many failed sign-in attempts. Try again later.", Map.of("Retry-After", String.valueOf(seconds)));
        }
        if (password == null || !encoder.matches(password, user.getPasswordHash())) {
            user.recordFailure(now, settings.maxFailedAttempts(), settings.lockDuration());
            users.save(user);
            log.warn("Failed sign-in for user {} (locked: {})", loggable(username), user.isLockedAt(now));
            throw unauthorized();
        }
        user.recordSuccess();
        users.save(user);
        return tokens.issue(user);
    }

    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "Unauthorized", INVALID_CREDENTIALS);
    }

    /** Usernames reach the log only if they match the registration pattern, so input cannot forge log lines. */
    private static String loggable(String username) {
        return PasswordPolicy.USERNAME.matcher(username).matches() ? username : "<invalid>";
    }

    private static String normalise(String username) {
        return username.strip().toLowerCase(Locale.ROOT);
    }
}
