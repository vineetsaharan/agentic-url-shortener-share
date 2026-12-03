package io.github.vineetsaharan.shortener.support;

import io.github.vineetsaharan.shortener.auth.ChallengeSender;
import io.github.vineetsaharan.shortener.auth.User;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Test delivery channel: remembers the codes it was asked to send so a test can play the part of the user's inbox. */
@Component
@ConditionalOnProperty(name = "shortener.auth.otp.delivery", havingValue = "capture")
public class CapturingChallengeSender implements ChallengeSender {

    private final Map<String, String> lastCode = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> sent = new ConcurrentHashMap<>();

    @Override
    public void send(User user, String code, Duration validFor) {
        lastCode.put(user.getUsername(), code);
        sent.computeIfAbsent(user.getUsername(), key -> new AtomicInteger()).incrementAndGet();
    }

    public String lastCodeFor(String username) {
        return lastCode.get(username);
    }

    public int sentCount(String username) {
        AtomicInteger count = sent.get(username);
        return count == null ? 0 : count.get();
    }
}
