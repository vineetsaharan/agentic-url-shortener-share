package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Durable record of a run's progress, written as it happens so a restarted process can pick the run up again.
 *
 * <p>The journal is written <em>after</em> the in-memory change it describes, so after a crash it can only be behind
 * reality, never ahead of it. Recovery relies on that: anything not recorded as finished is treated as not done. A write
 * that fails throws; the engine then safe-stops rather than carry on with progress it could not record.
 *
 * <p>The audit log stays the authoritative, tamper-evident history. The journal is working state, not evidence.
 */
public interface RunJournal {

    /** Records a new run. Fails if the id is already in use. */
    void register(RunRecord run);

    /** Upserts the latest state of a node. */
    void nodeState(String runId, StoredNode node);

    /** Appends a new artifact version. Versions are immutable, so storing the same version twice is a no-op. */
    void artifact(String runId, ArtifactVersion version);

    /** Records how the run ended. */
    void finish(String runId, StoredRunStatus status, String reason, Instant at);

    /** Moves an INTERRUPTED or STOPPED run back to RUNNING and counts the resume. Fails for any other status. */
    RunRecord markResumed(String runId);

    /** Returns a run that was claimed with {@link #markResumed} to INTERRUPTED because the resume was refused or failed. */
    void markInterrupted(String runId, String reason);

    /**
     * Marks every run still recorded as RUNNING as INTERRUPTED. Call once at startup, before this process starts any
     * run: a RUNNING record that no live process owns belongs to a process that died.
     *
     * @return the runs that were marked
     */
    List<RunRecord> markAllRunningInterrupted(String reason);

    Optional<RunRecord> find(String runId);

    /** All runs, newest first. */
    List<RunRecord> runs();

    /** The full stored state of a run. Fails if the run is unknown. */
    RunSnapshot load(String runId);
}
