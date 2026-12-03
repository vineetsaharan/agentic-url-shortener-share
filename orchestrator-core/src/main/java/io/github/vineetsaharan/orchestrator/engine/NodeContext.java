package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * What an agent knows when it runs: where it is in the workflow, how many times it has tried, what went
 * wrong before (including human review comments), the shared artifact store to read its inputs from, and a way
 * to ask a person a question.
 */
public final class NodeContext {

    private final String runId;
    private final NodeId nodeId;
    private final int attempt;
    private final boolean fallback;
    private final List<String> feedback;
    private final ArtifactStore artifacts;
    private final BooleanSupplier stopRequested;
    private final HumanInput humanInput;

    public NodeContext(String runId, NodeId nodeId, int attempt, boolean fallback, List<String> feedback,
                       ArtifactStore artifacts, BooleanSupplier stopRequested) {
        this(runId, nodeId, attempt, fallback, feedback, artifacts, stopRequested, HumanInput.unavailable());
    }

    public NodeContext(String runId, NodeId nodeId, int attempt, boolean fallback, List<String> feedback,
                       ArtifactStore artifacts, BooleanSupplier stopRequested, HumanInput humanInput) {
        this.runId = runId;
        this.nodeId = nodeId;
        this.attempt = attempt;
        this.fallback = fallback;
        this.feedback = List.copyOf(feedback);
        this.artifacts = artifacts;
        this.stopRequested = stopRequested;
        this.humanInput = humanInput;
    }

    public String runId() {
        return runId;
    }

    public NodeId nodeId() {
        return nodeId;
    }

    /** 1-based attempt number across primary attempts and the fallback. */
    public int attempt() {
        return attempt;
    }

    /** True when this execution is the fallback strategy, not the primary action. */
    public boolean isFallback() {
        return fallback;
    }

    /** Failure reasons and human review comments from earlier attempts, oldest first. */
    public List<String> feedback() {
        return feedback;
    }

    public ArtifactStore artifacts() {
        return artifacts;
    }

    /** Long-running agents should poll this and return early once the run has been safe-stopped. */
    public boolean stopRequested() {
        return stopRequested.getAsBoolean();
    }

    /** Asks a person questions and waits for the answers; see {@link HumanInput}. */
    public HumanInput humanInput() {
        return humanInput;
    }
}
