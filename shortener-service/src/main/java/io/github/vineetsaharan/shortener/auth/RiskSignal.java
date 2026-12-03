package io.github.vineetsaharan.shortener.auth;

/** A reason a sign-in attempt looks riskier than usual. Each has a configurable weight in {@code ShortenerProperties.Risk}. */
public enum RiskSignal {
    /** The account has proven devices, and this is not one of them. */
    NEW_DEVICE,
    /** The caller's country differs from the country of the account's last successful sign-in. */
    NEW_COUNTRY,
    /** Several wrong passwords were entered since the last successful sign-in. */
    RECENT_FAILURES,
    /** The client did not identify its device, so the attempt cannot be compared with history. */
    NO_DEVICE_ID
}
