package io.github.vineetsaharan.orchestrator.persistence;

/** Where a run stands according to the journal, which can disagree with reality after a crash. */
public enum StoredRunStatus {
    /** The journal says the run is executing. After a restart this is a lie until someone checks, see INTERRUPTED. */
    RUNNING,
    SUCCEEDED,
    FAILED,
    /** Safe-stopped on purpose by an operator, a policy or a budget. May be resumed by a person. */
    STOPPED,
    /** The process died while the run was RUNNING. May be resumed by a person. */
    INTERRUPTED,
    /** The run could not be set up or executed at all. */
    ERROR;

    public boolean isResumable() {
        return this == INTERRUPTED || this == STOPPED;
    }

    public boolean isFinished() {
        return this == SUCCEEDED || this == FAILED || this == ERROR;
    }
}
