package io.github.vineetsaharan.orchestrator.engine;

import java.time.Duration;

/**
 * Run-wide limits.
 *
 * @param maxTotalAttempts       budget of agent executions (including retries and fallbacks) across the whole run;
 *                               exceeding it safe-stops the run, which bounds cost and runaway loops
 * @param approvalTimeout        how long a human may take, for approvals and for questions; no answer means a
 *                               safe-stop, never an implicit approval or a guessed answer
 * @param maxPlanExtensionNodes  most nodes one plan extension may add; larger plans are refused
 */
public record EngineConfig(int maxTotalAttempts, Duration approvalTimeout, int maxPlanExtensionNodes) {

    public EngineConfig {
        if (maxTotalAttempts < 1) {
            throw new IllegalArgumentException("maxTotalAttempts must be at least 1");
        }
        if (approvalTimeout.isZero() || approvalTimeout.isNegative()) {
            throw new IllegalArgumentException("approvalTimeout must be positive");
        }
        if (maxPlanExtensionNodes < 1) {
            throw new IllegalArgumentException("maxPlanExtensionNodes must be at least 1");
        }
    }

    public EngineConfig(int maxTotalAttempts, Duration approvalTimeout) {
        this(maxTotalAttempts, approvalTimeout, 25);
    }

    public static EngineConfig defaults() {
        return new EngineConfig(100, Duration.ofHours(24));
    }
}
