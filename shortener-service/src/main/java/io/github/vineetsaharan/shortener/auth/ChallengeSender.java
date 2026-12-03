package io.github.vineetsaharan.shortener.auth;

import java.time.Duration;

/**
 * Delivers a one-time code to the account holder through a channel the attacker is unlikely to control (email, SMS,
 * an authenticator push). The service has no default implementation on purpose: with none configured it refuses to
 * start rather than silently skip the second step. Set {@code shortener.auth.otp.delivery=log} for local development.
 */
public interface ChallengeSender {

    void send(User user, String code, Duration validFor);
}
