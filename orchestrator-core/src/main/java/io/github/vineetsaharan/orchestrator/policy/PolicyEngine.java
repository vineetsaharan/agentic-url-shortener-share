package io.github.vineetsaharan.orchestrator.policy;

import io.github.vineetsaharan.orchestrator.engine.Gate;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.GateResult;
import io.github.vineetsaharan.orchestrator.policy.rules.DependencyAllowlistRule;
import io.github.vineetsaharan.orchestrator.policy.rules.MaxChangeSizeRule;
import io.github.vineetsaharan.orchestrator.policy.rules.NoSecretsRule;
import io.github.vineetsaharan.orchestrator.policy.rules.PathContainmentRule;
import io.github.vineetsaharan.orchestrator.policy.rules.SensitiveAreaEscalationRule;
import io.github.vineetsaharan.orchestrator.policy.rules.SensitiveDataRule;
import io.github.vineetsaharan.orchestrator.policy.rules.UnsafeCodePatternsRule;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Evaluates a set of rules against a node's proposed outputs and turns the result into a {@link Gate}, so
 * guardrails use the same mechanism as every other check in the workflow: strictest violation wins.
 * CRITICAL stops the run, BLOCK fails the attempt, ESCALATE forces human approval, otherwise the gate passes.
 */
public final class PolicyEngine {

    private final List<PolicyRule> rules;

    public PolicyEngine(List<PolicyRule> rules) {
        this.rules = List.copyOf(rules);
    }

    /** The default guardrail set for generated code and configuration. */
    public static PolicyEngine standard(Set<String> allowedPathPrefixes, Set<String> allowedDependencyGroups) {
        return new PolicyEngine(List.of(
                new NoSecretsRule(),
                new PathContainmentRule(allowedPathPrefixes),
                new UnsafeCodePatternsRule(),
                new DependencyAllowlistRule(allowedDependencyGroups),
                new SensitiveDataRule(),
                new SensitiveAreaEscalationRule(SensitiveAreaEscalationRule.DEFAULT_MARKERS),
                new MaxChangeSizeRule(50, 200_000)));
    }

    public List<PolicyRule> rules() {
        return rules;
    }

    public PolicyReport evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (PolicyRule rule : rules) {
            violations.addAll(rule.evaluate(context));
        }
        return new PolicyReport(violations);
    }

    public Gate asGate(String name) {
        return Gate.of(name, context -> {
            PolicyReport report = evaluate(context);
            return switch (report.strictest().orElse(null)) {
                case null -> GateResult.pass();
                case CRITICAL -> GateResult.critical(report.summary());
                case BLOCK -> GateResult.fail(report.summary());
                case ESCALATE -> GateResult.passWithApproval(report.summary());
            };
        });
    }
}
