package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Instant;
import java.util.List;

/**
 * What a human reviewer is asked to decide: the exact outputs a node proposes, before they are stored, and, when the
 * node would also extend the plan, exactly which nodes would be added.
 *
 * @param planSummary the nodes that would be added to the plan if this is approved; empty when the plan is unchanged
 */
public record ApprovalRequest(String runId, NodeId nodeId, String requestedBy, List<ProducedArtifact> proposed,
                              Instant requestedAt, String planSummary) {

    public ApprovalRequest {
        proposed = List.copyOf(proposed);
        planSummary = planSummary == null ? "" : planSummary;
    }

    public ApprovalRequest(String runId, NodeId nodeId, String requestedBy, List<ProducedArtifact> proposed, Instant requestedAt) {
        this(runId, nodeId, requestedBy, proposed, requestedAt, "");
    }
}
