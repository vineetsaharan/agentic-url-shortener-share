package io.github.vineetsaharan.orchestrator.persistence;

import java.time.Instant;

/**
 * What must survive a restart to start the same run again: which scenario, what was asked, by whom and where its files
 * live. The workflow itself is code, so it is rebuilt from these facts rather than stored.
 *
 * @param request   free-text input of the scenario; empty when the scenario takes none
 * @param directory the run's directory (workspace, snapshots, audit log) as the process that started it saw it
 */
public record RunRecord(String runId, String scenario, String request, String startedBy, Instant startedAt,
                        String directory, StoredRunStatus status, String reason, Instant finishedAt, int resumeCount) {

    public RunRecord {
        request = request == null ? "" : request;
        reason = reason == null ? "" : reason;
    }

    public static RunRecord started(String runId, String scenario, String request, String startedBy, Instant at,
                                    String directory) {
        return new RunRecord(runId, scenario, request, startedBy, at, directory, StoredRunStatus.RUNNING, "", null, 0);
    }

    public RunRecord withStatus(StoredRunStatus newStatus, String newReason, Instant newFinishedAt) {
        return new RunRecord(runId, scenario, request, startedBy, startedAt, directory, newStatus, newReason,
                newFinishedAt, resumeCount);
    }

    public RunRecord resumed() {
        return new RunRecord(runId, scenario, request, startedBy, startedAt, directory, StoredRunStatus.RUNNING, "",
                null, resumeCount + 1);
    }
}
