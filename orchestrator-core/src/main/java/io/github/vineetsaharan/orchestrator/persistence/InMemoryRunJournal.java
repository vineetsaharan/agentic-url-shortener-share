package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A {@link RunJournal} that lives in memory. It is the reference for the contract every journal must meet, so its tests
 * are reusable, and it lets code and tests run without a database. It does not survive a restart.
 */
public final class InMemoryRunJournal implements RunJournal {

    private final Map<String, RunRecord> runs = new LinkedHashMap<>();
    private final Map<String, Map<NodeId, StoredNode>> nodes = new LinkedHashMap<>();
    private final Map<String, List<ArtifactVersion>> artifacts = new LinkedHashMap<>();

    @Override
    public synchronized void register(RunRecord run) {
        if (runs.putIfAbsent(run.runId(), run) != null) {
            throw new IllegalStateException("Run already exists: " + run.runId());
        }
    }

    @Override
    public synchronized void nodeState(String runId, StoredNode node) {
        known(runId);
        nodes.computeIfAbsent(runId, key -> new LinkedHashMap<>()).put(node.id(), node);
    }

    @Override
    public synchronized void artifact(String runId, ArtifactVersion version) {
        known(runId);
        List<ArtifactVersion> stored = artifacts.computeIfAbsent(runId, key -> new ArrayList<>());
        boolean present = stored.stream().anyMatch(v -> v.name().equals(version.name()) && v.version() == version.version());
        if (!present) {
            stored.add(version);
        }
    }

    @Override
    public synchronized void finish(String runId, StoredRunStatus status, String reason, Instant at) {
        runs.put(runId, known(runId).withStatus(status, reason, at));
    }

    @Override
    public synchronized RunRecord markResumed(String runId) {
        RunRecord run = known(runId);
        if (!run.status().isResumable()) {
            throw new IllegalStateException("Run " + runId + " is " + run.status() + " and cannot be resumed");
        }
        RunRecord resumed = run.resumed();
        runs.put(runId, resumed);
        return resumed;
    }

    @Override
    public synchronized void markInterrupted(String runId, String reason) {
        runs.put(runId, known(runId).withStatus(StoredRunStatus.INTERRUPTED, reason, null));
    }

    @Override
    public synchronized List<RunRecord> markAllRunningInterrupted(String reason) {
        List<RunRecord> marked = new ArrayList<>();
        for (RunRecord run : List.copyOf(runs.values())) {
            if (run.status() == StoredRunStatus.RUNNING) {
                RunRecord interrupted = run.withStatus(StoredRunStatus.INTERRUPTED, reason, null);
                runs.put(run.runId(), interrupted);
                marked.add(interrupted);
            }
        }
        return marked;
    }

    @Override
    public synchronized Optional<RunRecord> find(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    @Override
    public synchronized List<RunRecord> runs() {
        return runs.values().stream().sorted(Comparator.comparing(RunRecord::startedAt).reversed()).toList();
    }

    @Override
    public synchronized RunSnapshot load(String runId) {
        RunRecord run = known(runId);
        return new RunSnapshot(run, List.copyOf(nodes.getOrDefault(runId, Map.of()).values()),
                List.copyOf(artifacts.getOrDefault(runId, List.of())));
    }

    private RunRecord known(String runId) {
        RunRecord run = runs.get(runId);
        if (run == null) {
            throw new IllegalArgumentException("Unknown run: " + runId);
        }
        return run;
    }
}
