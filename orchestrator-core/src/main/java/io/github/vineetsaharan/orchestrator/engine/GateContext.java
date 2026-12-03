package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.List;

/**
 * What a gate may inspect. Entry gates see no outputs yet; exit gates see the outputs the node proposed,
 * before they are stored.
 */
public record GateContext(String runId, NodeId nodeId, ArtifactStore artifacts, List<ProducedArtifact> outputs) {

    public GateContext {
        outputs = List.copyOf(outputs);
    }
}
