package io.github.vineetsaharan.orchestrator.engine;

import java.time.Duration;

/** Waiting between retries, behind an interface so tests do not really sleep. */
@FunctionalInterface
public interface Sleeper {

    void sleep(Duration duration) throws InterruptedException;

    static Sleeper system() {
        return duration -> Thread.sleep(duration.toMillis());
    }
}
