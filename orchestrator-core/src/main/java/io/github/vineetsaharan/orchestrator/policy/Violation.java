package io.github.vineetsaharan.orchestrator.policy;

/**
 * One broken rule. The message must never contain the offending value itself (a leaked secret would
 * otherwise be copied into logs and the audit trail); it names the rule, the artifact and the kind of problem.
 *
 * @param artifact the artifact concerned, or null for run-level findings
 */
public record Violation(String ruleId, Category category, Severity severity, String artifact, String message) {

    @Override
    public String toString() {
        return "[" + ruleId + "] " + message;
    }
}
