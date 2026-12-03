package io.github.vineetsaharan.orchestrator.metrics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Summary of a set of durations. All values are {@link Duration#ZERO} when {@code count} is 0. */
public record LatencyStats(int count, Duration mean, Duration p95, Duration max) {

    public static LatencyStats of(List<Duration> samples) {
        if (samples.isEmpty()) {
            return new LatencyStats(0, Duration.ZERO, Duration.ZERO, Duration.ZERO);
        }
        List<Duration> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        long totalMillis = 0;
        for (Duration sample : sorted) {
            totalMillis += sample.toMillis();
        }
        int nearestRank = (int) Math.ceil(0.95 * sorted.size());
        return new LatencyStats(sorted.size(), Duration.ofMillis(totalMillis / sorted.size()),
                sorted.get(nearestRank - 1), sorted.get(sorted.size() - 1));
    }
}
