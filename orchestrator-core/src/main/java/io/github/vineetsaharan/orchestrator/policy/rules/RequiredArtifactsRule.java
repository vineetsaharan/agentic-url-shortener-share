package io.github.vineetsaharan.orchestrator.policy.rules;

import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.policy.Category;
import io.github.vineetsaharan.orchestrator.policy.PolicyRule;
import io.github.vineetsaharan.orchestrator.policy.Severity;
import io.github.vineetsaharan.orchestrator.policy.Violation;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * CMP-002: release readiness requires evidence. Every named artifact (architecture overview, test report,
 * runbook, ...) must exist in the store or be among the node's proposed outputs. Typically attached to the
 * release-readiness node only.
 */
public final class RequiredArtifactsRule implements PolicyRule {

    private final Set<String> requiredNames;

    public RequiredArtifactsRule(Set<String> requiredNames) {
        this.requiredNames = new TreeSet<>(requiredNames);
    }

    @Override
    public String id() {
        return "CMP-002";
    }

    @Override
    public Category category() {
        return Category.COMPLIANCE;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        Set<String> proposed = new TreeSet<>();
        for (ProducedArtifact output : context.outputs()) {
            proposed.add(output.name());
        }
        for (String name : requiredNames) {
            if (!proposed.contains(name) && context.artifacts().latest(name).isEmpty()) {
                violations.add(new Violation(id(), category(), Severity.BLOCK, name,
                        "required artifact '" + name + "' is missing"));
            }
        }
        return violations;
    }
}
