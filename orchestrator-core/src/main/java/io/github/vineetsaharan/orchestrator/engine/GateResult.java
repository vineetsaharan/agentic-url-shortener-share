package io.github.vineetsaharan.orchestrator.engine;

/**
 * @param passed           whether the gate allows the workflow to proceed
 * @param critical         when failing, true means "stop the whole run now" (for example a secret in the output)
 *                         instead of the normal retry, fallback and rollback handling
 * @param requiresApproval when passing, true means "allowed, but only after a human approves", even if the
 *                         workflow did not mark the node high-impact (change control decided it from the output)
 */
public record GateResult(boolean passed, boolean critical, boolean requiresApproval, String message) {

    public static GateResult pass() {
        return new GateResult(true, false, false, "");
    }

    public static GateResult passWithApproval(String message) {
        return new GateResult(true, false, true, message);
    }

    public static GateResult fail(String message) {
        return new GateResult(false, false, false, message);
    }

    public static GateResult critical(String message) {
        return new GateResult(false, true, false, message);
    }
}
