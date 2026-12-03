package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ApiException;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Issues and checks one-time-code challenges.
 *
 * <p>Design points, each of which closes a specific attack:
 * <ul>
 *   <li>codes come from a cryptographic random source and are stored only as a keyed hash;</li>
 *   <li>a challenge is single-use, short-lived, and limited to a few attempts, so guessing six digits is hopeless;</li>
 *   <li>it is bound to the device that started it, so a code intercepted elsewhere is useless;</li>
 *   <li>starting a new challenge retires the previous one, and the number issued per account is capped, so the
 *       delivery channel cannot be used to flood the user;</li>
 *   <li>every failure except "too many attempts" is the same response, so a caller learns nothing from it.</li>
 * </ul>
 */
@Service
public class ChallengeService {

    public record Issued(String challengeId, Duration validFor) { }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration ISSUE_WINDOW = Duration.ofMinutes(10);

    private final LoginChallengeRepository challenges;
    private final ChallengeSender sender;
    private final SecretHasher hasher;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final ShortenerProperties.Otp settings;

    public ChallengeService(LoginChallengeRepository challenges, ChallengeSender sender, SecretHasher hasher,
                            TransactionTemplate transactions, Clock clock, ShortenerProperties properties) {
        this.challenges = challenges;
        this.sender = sender;
        this.hasher = hasher;
        this.transactions = transactions;
        this.clock = clock;
        this.settings = properties.auth().otp();
    }

    public Issued issue(User user, LoginContext context) {
        Instant now = clock.instant();
        if (challenges.countByUserIdAndCreatedAtAfter(user.getId(), now.minus(ISSUE_WINDOW)) >= settings.maxIssuedPerTenMinutes()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts",
                    "Too many verification codes were requested. Try again later.",
                    Map.of("Retry-After", String.valueOf(ISSUE_WINDOW.toSeconds())));
        }
        String id = UUID.randomUUID().toString();
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        LoginChallenge challenge = new LoginChallenge(id, user.getId(), hasher.hash("otp:" + id, code),
                context.hasDevice() ? hasher.hash("device", context.deviceId()) : null,
                context.countryKnown() ? context.country() : null, now, now.plus(settings.ttl()));
        transactions.executeWithoutResult(status -> {
            challenges.retirePending(user.getId());
            challenges.save(challenge);
        });
        sender.send(user, code, settings.ttl());
        return new Issued(id, settings.ttl());
    }

    /**
     * Checks a code. Returns the user id the challenge belongs to when it is right; otherwise throws, always with the
     * same 401, except that running out of attempts is a 429 so the client knows to start over.
     */
    public Long verify(String challengeId, String code, LoginContext context) {
        Instant now = clock.instant();
        LoginChallenge challenge = challenges.findById(challengeId).orElseThrow(ChallengeService::invalid);
        if (!challenge.isUsableAt(now)) {
            throw invalid();
        }
        if (challenge.getAttempts() >= settings.maxAttempts()) {
            challenge.consume();
            challenges.save(challenge);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts",
                    "Too many incorrect codes. Sign in again to get a new one.");
        }
        challenge.recordAttempt();

        boolean deviceMatches = challenge.getDeviceHash() == null
                || (context.hasDevice() && constantTimeEquals(challenge.getDeviceHash(), hasher.hash("device", context.deviceId())));
        boolean codeMatches = code != null
                && constantTimeEquals(challenge.getCodeHash(), hasher.hash("otp:" + challengeId, code.strip()));
        if (!deviceMatches || !codeMatches) {
            challenges.save(challenge);
            throw invalid();
        }
        challenge.consume();
        challenges.save(challenge);
        return challenge.getUserId();
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "Unauthorized", "The code is invalid or has expired.");
    }
}
