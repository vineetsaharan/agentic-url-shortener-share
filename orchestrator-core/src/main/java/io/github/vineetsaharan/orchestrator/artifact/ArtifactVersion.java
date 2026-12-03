package io.github.vineetsaharan.orchestrator.artifact;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Instant;
import java.util.List;

/**
 * One immutable version of an artifact (a spec, design, code diff, test report, ...) together with the
 * facts needed to explain it later.
 *
 * @param contentHash SHA-256 of {@code content}; equal hashes mean equal content
 * @param producedBy  the agent or human that produced it
 * @param producerNode the workflow node that ran when it was produced
 * @param inputs      the exact artifact versions it was derived from: the decision lineage
 * @param rationale   why this version exists, e.g. "revised after reviewer rejection"
 */
public record ArtifactVersion(String name, int version, String content, String contentHash, String producedBy,
                              NodeId producerNode, List<ArtifactRef> inputs, String rationale, Instant createdAt) {

    public ArtifactVersion {
        inputs = List.copyOf(inputs);
    }

    public ArtifactRef ref() {
        return new ArtifactRef(name, version);
    }
}
