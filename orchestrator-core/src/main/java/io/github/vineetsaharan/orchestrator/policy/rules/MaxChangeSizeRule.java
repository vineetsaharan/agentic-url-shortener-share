package io.github.vineetsaharan.orchestrator.policy.rules;

import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.policy.Category;
import io.github.vineetsaharan.orchestrator.policy.PolicyRule;
import io.github.vineetsaharan.orchestrator.policy.Severity;
import io.github.vineetsaharan.orchestrator.policy.Violation;

import java.util.ArrayList;
import java.util.List;

/**
 * CHG-002: bounded blast radius. One node may not propose an unreviewably large change; an oversized
 * change is blocked so the agent has to split the work into smaller, reviewable steps.
 */
public final class MaxChangeSizeRule implements PolicyRule {

    private final int maxArtifacts;
    private final int maxCharsPerArtifact;

    public MaxChangeSizeRule(int maxArtifacts, int maxCharsPerArtifact) {
        this.maxArtifacts = maxArtifacts;
        this.maxCharsPerArtifact = maxCharsPerArtifact;
    }

    @Override
    public String id() {
        return "CHG-002";
    }

    @Override
    public Category category() {
        return Category.CHANGE_CONTROL;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        if (context.outputs().size() > maxArtifacts) {
            violations.add(new Violation(id(), category(), Severity.BLOCK, null,
                    "change has " + context.outputs().size() + " artifacts, more than the limit of " + maxArtifacts));
        }
        for (ProducedArtifact artifact : context.outputs()) {
            if (artifact.content().length() > maxCharsPerArtifact) {
                violations.add(new Violation(id(), category(), Severity.BLOCK, artifact.name(),
                        "artifact '" + artifact.name() + "' is " + artifact.content().length()
                                + " characters, more than the limit of " + maxCharsPerArtifact));
            }
        }
        return violations;
    }
}
