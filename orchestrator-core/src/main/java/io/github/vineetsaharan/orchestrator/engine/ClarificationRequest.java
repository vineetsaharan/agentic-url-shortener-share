package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Instant;
import java.util.List;

/** Questions a node is waiting for a person to answer. */
public record ClarificationRequest(String runId, NodeId nodeId, String askedBy, List<Question> questions, Instant requestedAt) {

    public ClarificationRequest {
        questions = List.copyOf(questions);
    }
}
