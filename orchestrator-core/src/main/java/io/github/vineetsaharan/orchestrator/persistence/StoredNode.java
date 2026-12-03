package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.run.NodeState;

import java.time.Instant;
import java.util.List;

/**
 * The last known state of one node, with enough of its definition to draw the plan of a run whose process is gone.
 * Nodes that never left PENDING are not stored; absence means PENDING.
 */
public record StoredNode(NodeId id, String description, List<NodeId> dependsOn, boolean highImpact, NodeState state,
                         String reason, Instant updatedAt) {

    public StoredNode {
        dependsOn = List.copyOf(dependsOn);
        description = description == null ? "" : description;
        reason = reason == null ? "" : reason;
    }
}
