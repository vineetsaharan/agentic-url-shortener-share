package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ApiException;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import io.micrometer.core.instrument.MeterRegistry;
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
    private final TrustedDeviceRepository devices;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final TokenService tokens;
    private final RiskEngine risk;
    private final ChallengeService challenges;
    private final SecretHasher hasher;
    private final MeterRegistry meters;
    private final Clock clock;
    private final ShortenerProperties.Auth settings;
    /** Verified against when the username does not exist, so a missing user costs the same time as a wrong password. */
    private final String dummyHash;

    public AuthService(UserRepository users, TrustedDeviceRepository devices, PasswordEncoder encoder, PasswordPolicy policy,
                       TokenService tokens, RiskEngine risk, ChallengeService challenges, SecretHasher hasher,
                       MeterRegistry meters, Clock clock, ShortenerProperties properties) {
        this.users = users;
        this.devices = devices;
        this.encoder = encoder;
        this.policy = policy;
        this.tokens = tokens;
        this.risk = risk;
        this.challenges = challenges;
        this.hasher = hasher;
        this.meters = meters;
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

    /**
     * Checks the password, then scores the attempt. Low risk gets a token; medium risk gets a one-time-code challenge to
     * complete with {@link #verify}; very high risk is refused. Password failures, lockout and the uniform error for
     * unknown users behave exactly as before.
     */
    public LoginResult login(String rawUsername, String password, LoginContext context) {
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

        boolean hasTrusted = devices.existsByUserId(user.getId());
        boolean deviceTrusted = context.hasDevice() && devices.findByUserIdAndDeviceHash(user.getId(), deviceHash(context)).isPresent();
        RiskAssessment assessment = risk.assess(user, hasTrusted, deviceTrusted, context);
        meters.counter("shortener.auth.risk.decisions", "decision", assessment.decision().name()).increment();
        log.info("Sign-in risk for user {}: score {} signals {} decision {}", loggable(username), assessment.score(),
                assessment.signals(), assessment.decision());

        return switch (assessment.decision()) {
            case DENY -> throw new ApiException(HttpStatus.FORBIDDEN, "Sign-in blocked",
                    "This sign-in attempt was blocked. Try again from a device you have used before, or contact support.");
            case STEP_UP -> new LoginResult.ChallengeRequired(challenges.issue(user, context));
            case ALLOW -> new LoginResult.Authenticated(complete(user, context, TokenService.PASSWORD_ONLY));
        };
    }

    /** Completes a sign-in that needed a second step. */
    public TokenService.Token verify(String challengeId, String code, LoginContext context) {
        Long userId = challenges.verify(challengeId, code, context);
        User user = users.findById(userId).orElseThrow(AuthService::unauthorized);
        return complete(user, context, TokenService.PASSWORD_AND_OTP);
    }

    private TokenService.Token complete(User user, LoginContext context, java.util.List<String> methods) {
        user.recordSuccess();
        user.recordLoginCountry(context.country());
        users.save(user);
        if (context.hasDevice()) {
            trust(user, context);
        }
        return tokens.issue(user, methods);
    }

    /** A device becomes familiar only after a successful sign-in from it (first sign-in, or after the second step). */
    private void trust(User user, LoginContext context) {
        String hash = deviceHash(context);
        var existing = devices.findByUserIdAndDeviceHash(user.getId(), hash);
        if (existing.isPresent()) {
            existing.get().seenAt(clock.instant());
            devices.save(existing.get());
            return;
        }
        try {
            devices.saveAndFlush(new TrustedDevice(user.getId(), hash, clock.instant()));
        } catch (DataIntegrityViolationException raced) {
            // The same device was recorded by a concurrent request; nothing more to do.
        }
    }

    private String deviceHash(LoginContext context) {
        return hasher.hash("device", context.deviceId());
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
