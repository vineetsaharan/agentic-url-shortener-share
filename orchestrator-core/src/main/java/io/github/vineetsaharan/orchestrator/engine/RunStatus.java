package io.github.vineetsaharan.orchestrator.engine;

public enum RunStatus {
    /** Every node completed or was skipped. */
    SUCCEEDED,
    /** A node failed for good (after retries, fallback and rollback) and the run halted. */
    FAILED,
    /** The run was safe-stopped: operator command, critical policy violation, exhausted budget or timeout. */
    STOPPED
}
