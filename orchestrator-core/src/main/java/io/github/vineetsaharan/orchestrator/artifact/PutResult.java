package io.github.vineetsaharan.orchestrator.artifact;

/**
 * @param artifact the stored version
 * @param changed  false when identical content and inputs were already the latest version, so nothing new
 *                 was stored and downstream work does not need to re-run
 */
public record PutResult(ArtifactVersion artifact, boolean changed) {
}
