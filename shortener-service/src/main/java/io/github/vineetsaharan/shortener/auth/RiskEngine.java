package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Scores a sign-in attempt whose password was correct. Pure and deterministic: the same inputs and policy always give
 * the same answer, so decisions are explainable and the policy is testable without a database.
 *
 * <p>The policy is data ({@link ShortenerProperties.Risk}), not code: weights and thresholds change by configuration. By
 * default one strong signal (a new device) asks for a second step, a weaker one (a new country) alone does not, and
 * only several strong signals together refuse the attempt.
 */
@Component
public class RiskEngine {

    private final ShortenerProperties.Risk policy;

    public RiskEngine(ShortenerProperties properties) {
        this.policy = properties.auth().risk();
    }

    /**
     * @param hasTrustedDevices whether the account has any device it has proven it controls
     * @param deviceTrusted     whether this attempt's device is one of them
     */
    public RiskAssessment assess(User user, boolean hasTrustedDevices, boolean deviceTrusted, LoginContext context) {
        List<RiskSignal> signals = new ArrayList<>();
        int score = 0;

        if (!context.hasDevice()) {
            signals.add(RiskSignal.NO_DEVICE_ID);
            score += policy.noDeviceIdWeight();
        } else if (hasTrustedDevices && !deviceTrusted) {
            signals.add(RiskSignal.NEW_DEVICE);
            score += policy.newDeviceWeight();
        }
        String last = user.getLastLoginCountry();
        if (context.countryKnown() && last != null && !LoginContext.UNKNOWN_COUNTRY.equals(last) && !last.equals(context.country())) {
            signals.add(RiskSignal.NEW_COUNTRY);
            score += policy.newCountryWeight();
        }
        if (user.getFailedAttempts() >= policy.recentFailureThreshold()) {
            signals.add(RiskSignal.RECENT_FAILURES);
            score += policy.recentFailuresWeight();
        }

        score = Math.min(100, score);
        RiskDecision decision = score >= policy.denyThreshold() ? RiskDecision.DENY
                : score >= policy.stepUpThreshold() ? RiskDecision.STEP_UP
                : RiskDecision.ALLOW;
        return new RiskAssessment(score, signals, decision);
    }
}
