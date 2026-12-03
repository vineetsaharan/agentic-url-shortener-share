package io.github.vineetsaharan.orchestrator.artifact;

/** Points at one specific version of a named artifact, e.g. {@code design-doc@2}. */
public record ArtifactRef(String name, int version) {

    public ArtifactRef {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Artifact name must not be blank");
        }
        if (version < 1) {
            throw new IllegalArgumentException("Artifact versions start at 1");
        }
    }

    @Override
    public String toString() {
        return name + "@" + version;
    }
}
