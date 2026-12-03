package io.github.vineetsaharan.orchestrator.run;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of a node within one run. The allowed moves are the only legal ones; anything else
 * is a bug in the engine and is rejected rather than silently accepted.
 *
 * <pre>
 * PENDING ──▶ READY ──▶ RUNNING ──▶ SUCCEEDED ──▶ STALE (upstream changed) ──▶ READY
 *                          │  ▲          ▲
 *                          │  │          │ approved
 *                          │  │     AWAITING_APPROVAL
 *                          ▼  │
 *                        FAILED ──▶ RETRYING ──▶ RUNNING
 *                          │
 *                          └──▶ ROLLED_BACK ──▶ READY (re-plan / fallback)
 * </pre>
 *
 * Any non-terminal state may also move to {@link #CANCELLED} (safe-stop) or, before it starts,
 * {@link #SKIPPED}.
 */
public enum NodeState {
    PENDING,
    READY,
    RUNNING,
    AWAITING_APPROVAL,
    SUCCEEDED,
    FAILED,
    RETRYING,
    ROLLED_BACK,
    STALE,
    SKIPPED,
    CANCELLED;

    private Set<NodeState> allowedNext() {
        return switch (this) {
            // A stale node starts again exactly as a pending one does.
            case PENDING, STALE -> EnumSet.of(READY, SKIPPED, CANCELLED);
            case READY -> EnumSet.of(RUNNING, SKIPPED, CANCELLED);
            case RUNNING -> EnumSet.of(SUCCEEDED, AWAITING_APPROVAL, FAILED, STALE, CANCELLED);
            case AWAITING_APPROVAL -> EnumSet.of(SUCCEEDED, FAILED, STALE, CANCELLED);
            case SUCCEEDED -> EnumSet.of(STALE);
            case FAILED -> EnumSet.of(RETRYING, ROLLED_BACK, CANCELLED);
            case RETRYING -> EnumSet.of(RUNNING, FAILED, CANCELLED);
            case ROLLED_BACK -> EnumSet.of(READY, CANCELLED);
            case SKIPPED, CANCELLED -> EnumSet.noneOf(NodeState.class);
        };
    }

    public boolean canTransitionTo(NodeState next) {
        return allowedNext().contains(next);
    }

    /**
     * True when the node needs no further action on its own. {@link #FAILED} is deliberately not
     * terminal: retry, fallback or rollback is the engine's decision. {@link #SUCCEEDED} is terminal
     * until upstream changes make it {@link #STALE}.
     */
    public boolean isTerminal() {
        return this == SUCCEEDED || this == SKIPPED || this == CANCELLED || this == ROLLED_BACK;
    }

    /** True when downstream nodes may treat this node's output as available. */
    public boolean satisfiesDependents() {
        return this == SUCCEEDED || this == SKIPPED;
    }
}
