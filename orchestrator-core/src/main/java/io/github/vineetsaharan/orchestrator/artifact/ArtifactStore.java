package io.github.vineetsaharan.orchestrator.artifact;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.List;
import java.util.Optional;

/**
 * Versioned store of everything the agents produce, with the provenance of each version.
 * Versions are never changed or deleted; a revision is a new version.
 */
public interface ArtifactStore {

    /**
     * Stores a new version of {@code name}. If the latest version has the same content and the same
     * inputs, nothing is stored and {@code changed} is false.
     *
     * @throws IllegalArgumentException if any input does not exist
     */
    PutResult put(String name, String content, String producedBy, NodeId producerNode,
                  List<ArtifactRef> inputs, String rationale);

    Optional<ArtifactVersion> latest(String name);

    /** Names of all artifacts that have at least one version, sorted. */
    List<String> names();

    ArtifactVersion get(ArtifactRef ref);

    /** All versions of {@code name}, oldest first. */
    List<ArtifactVersion> history(String name);

    /** Everything {@code ref} was derived from, directly or transitively, nearest first. */
    List<ArtifactVersion> lineage(ArtifactRef ref);

    /** Every version derived from {@code ref}, directly or transitively: the blast radius of changing it. */
    List<ArtifactVersion> dependentsOf(ArtifactRef ref);

    /**
     * Inputs of {@code ref} whose latest version has different content from the version used. Versions
     * with identical content do not count, so a re-run that changes nothing does not cause a cascade.
     */
    List<ArtifactRef> outdatedInputs(ArtifactRef ref);
}
