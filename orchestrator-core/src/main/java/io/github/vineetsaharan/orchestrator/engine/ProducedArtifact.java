package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;

import java.util.List;

/** An output an agent proposes. It only enters the artifact store after the node's gates and approval pass. */
public record ProducedArtifact(String name, String content, List<ArtifactRef> inputs, String rationale) {

    public ProducedArtifact {
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        rationale = rationale == null ? "" : rationale;
    }

    public static ProducedArtifact of(String name, String content, ArtifactRef... inputs) {
        return new ProducedArtifact(name, content, List.of(inputs), "");
    }
}
