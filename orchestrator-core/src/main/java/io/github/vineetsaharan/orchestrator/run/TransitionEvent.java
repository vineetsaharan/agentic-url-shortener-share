package io.github.vineetsaharan.orchestrator.run;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Instant;

/** One recorded change of a node's state; the raw material for the audit log and metrics. */
public record TransitionEvent(String runId, NodeId nodeId, NodeState from, NodeState to, Instant at, String reason) {
}
