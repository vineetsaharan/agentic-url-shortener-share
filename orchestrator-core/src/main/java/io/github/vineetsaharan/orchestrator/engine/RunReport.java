package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.run.NodeState;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record RunReport(String runId, RunStatus status, String reason, Map<NodeId, NodeState> nodeStates,
                        Instant startedAt, Instant finishedAt) {

    /** The states are copied, in the order given, so a report cannot be changed by whoever built it or reads it. */
    public RunReport {
        nodeStates = Collections.unmodifiableMap(new LinkedHashMap<>(nodeStates));
    }

    public Duration duration() {
        return Duration.between(startedAt, finishedAt);
    }
}
