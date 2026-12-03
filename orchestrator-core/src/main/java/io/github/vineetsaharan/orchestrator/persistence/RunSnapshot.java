package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.run.NodeState;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything the journal holds about one run: its record, last node states and every artifact version, oldest first. */
public record RunSnapshot(RunRecord run, List<StoredNode> nodes, List<ArtifactVersion> artifacts) {

    public RunSnapshot {
        nodes = List.copyOf(nodes);
        artifacts = List.copyOf(artifacts);
    }

    public Map<NodeId, NodeState> states() {
        Map<NodeId, NodeState> states = new LinkedHashMap<>();
        nodes.forEach(node -> states.put(node.id(), node.state()));
        return states;
    }
}
