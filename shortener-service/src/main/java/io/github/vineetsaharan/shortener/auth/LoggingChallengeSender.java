package io.github.vineetsaharan.shortener.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Development-only delivery: writes the code to the log so a developer can complete the second step locally. Anyone
 * who can read the log can sign in, so this must never be enabled where logs are shared. It exists only when
 * {@code shortener.auth.otp.delivery=log} is set explicitly.
 */
@Component
@ConditionalOnProperty(name = "shortener.auth.otp.delivery", havingValue = "log")
public class LoggingChallengeSender implements ChallengeSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingChallengeSender.class);

    public LoggingChallengeSender() {
        log.warn("One-time codes are delivered by writing them to the log. DEVELOPMENT ONLY: never enable this where logs are shared.");
    }

    @Override
    public void send(User user, String code, Duration validFor) {
        log.warn("DEV ONLY one-time code for user {}: {} (valid {} minutes)", user.getUsername(), code, validFor.toMinutes());
    }
}
