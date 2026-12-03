package io.github.vineetsaharan.orchestrator.policy;

/** Ordered from mildest to strictest; the strictest violation decides what the gate does. */
public enum Severity {
    /** Allowed only after a human approves, even if the node is not marked high-impact. */
    ESCALATE,
    /** Output rejected; the agent may retry with the violation as feedback. */
    BLOCK,
    /** Stop the whole run now: continuing could do real harm (leaked secret, path escape). */
    CRITICAL
}
