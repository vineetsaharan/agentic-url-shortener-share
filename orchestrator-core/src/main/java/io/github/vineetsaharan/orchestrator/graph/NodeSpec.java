package io.github.vineetsaharan.orchestrator.graph;

import java.util.Set;

/**
 * Static definition of one workflow node.
 *
 * @param id          unique id within the graph
 * @param description what the node does, shown in reports and the dashboard
 * @param dependsOn   nodes that must be finished before this one may start (a join when more than one)
 * @param highImpact  true when the node's output changes auth, schema or the public API, so it needs human approval
 */
public record NodeSpec(NodeId id, String description, Set<NodeId> dependsOn, boolean highImpact) {

    public NodeSpec {
        if (id == null) {
            throw new IllegalArgumentException("Node id is required");
        }
        description = description == null ? "" : description;
        dependsOn = dependsOn == null ? Set.of() : Set.copyOf(dependsOn);
    }
}
