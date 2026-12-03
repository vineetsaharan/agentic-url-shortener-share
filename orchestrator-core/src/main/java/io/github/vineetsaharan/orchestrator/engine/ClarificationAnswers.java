package io.github.vineetsaharan.orchestrator.engine;

import java.time.Instant;
import java.util.Map;

public record ClarificationAnswers(String answeredBy, Map<String, String> values, Instant answeredAt) {

    public ClarificationAnswers {
        values = Map.copyOf(values);
    }
}
