package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.List;

/** What a node's planner sees when deciding whether the plan must grow: the outputs the node just proposed. */
public record PlanContext(String runId, NodeId nodeId, ArtifactStore artifacts, List<ProducedArtifact> outputs) {

    public PlanContext {
        outputs = List.copyOf(outputs);
    }
}
