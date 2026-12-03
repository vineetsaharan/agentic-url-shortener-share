package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.artifact.PutResult;
import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.List;
import java.util.Optional;

/** An {@link ArtifactStore} that also writes each new version to the journal. Reads are served by the wrapped store. */
public final class JournalingArtifactStore implements ArtifactStore {

    private final ArtifactStore delegate;
    private final RunJournal journal;
    private final String runId;

    public JournalingArtifactStore(ArtifactStore delegate, RunJournal journal, String runId) {
        this.delegate = delegate;
        this.journal = journal;
        this.runId = runId;
    }

    @Override
    public PutResult put(String name, String content, String producedBy, NodeId producerNode, List<ArtifactRef> inputs,
                         String rationale) {
        PutResult result = delegate.put(name, content, producedBy, producerNode, inputs, rationale);
        if (result.changed()) {
            journal.artifact(runId, result.artifact());
        }
        return result;
    }

    @Override
    public Optional<ArtifactVersion> latest(String name) {
        return delegate.latest(name);
    }

    @Override
    public List<String> names() {
        return delegate.names();
    }

    @Override
    public ArtifactVersion get(ArtifactRef ref) {
        return delegate.get(ref);
    }

    @Override
    public List<ArtifactVersion> history(String name) {
        return delegate.history(name);
    }

    @Override
    public List<ArtifactVersion> lineage(ArtifactRef ref) {
        return delegate.lineage(ref);
    }

    @Override
    public List<ArtifactVersion> dependentsOf(ArtifactRef ref) {
        return delegate.dependentsOf(ref);
    }

    @Override
    public List<ArtifactRef> outdatedInputs(ArtifactRef ref) {
        return delegate.outdatedInputs(ref);
    }
}
