package io.github.vineetsaharan.shortener.auth;

import java.util.List;

/**
 * The outcome of scoring one sign-in attempt. The signals are kept with the score so a decision can always be
 * explained in the logs ("step-up because NEW_DEVICE") without recording anything about the user's data.
 */
public record RiskAssessment(int score, List<RiskSignal> signals, RiskDecision decision) {

    public RiskAssessment {
        signals = List.copyOf(signals);
    }
}
