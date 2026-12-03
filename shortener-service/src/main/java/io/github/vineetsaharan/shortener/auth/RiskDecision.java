package io.github.vineetsaharan.shortener.auth;

public enum RiskDecision {
    /** Password alone is enough. */
    ALLOW,
    /** Ask for a second step before issuing a token. */
    STEP_UP,
    /** Refuse the attempt even though the password was right. */
    DENY
}
