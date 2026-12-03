package io.github.vineetsaharan.orchestrator.policy.rules;

import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.policy.Category;
import io.github.vineetsaharan.orchestrator.policy.PolicyRule;
import io.github.vineetsaharan.orchestrator.policy.Severity;
import io.github.vineetsaharan.orchestrator.policy.Violation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * CHG-001: change control decided from the actual output, not only from how the workflow was drawn. If an
 * artifact touches authentication, security, database migrations, the API contract, the build, or the
 * pipeline definition, a human must approve it, even when the node was not marked high-impact.
 */
public final class SensitiveAreaEscalationRule implements PolicyRule {

    public static final List<String> DEFAULT_MARKERS = List.of(
            "/auth/", "/security/", "db/migration", "specs/", ".github/workflows", "pom.xml", "claude.md");

    private final List<String> markers;

    public SensitiveAreaEscalationRule(List<String> markers) {
        this.markers = markers.stream().map(m -> m.toLowerCase(Locale.ROOT)).toList();
    }

    @Override
    public String id() {
        return "CHG-001";
    }

    @Override
    public Category category() {
        return Category.CHANGE_CONTROL;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (ProducedArtifact artifact : context.outputs()) {
            String name = artifact.name().replace('\\', '/').toLowerCase(Locale.ROOT);
            for (String marker : markers) {
                if (name.contains(marker)) {
                    violations.add(new Violation(id(), category(), Severity.ESCALATE, artifact.name(),
                            "artifact '" + artifact.name() + "' touches a sensitive area ('" + marker
                                    + "') and needs human approval"));
                    break;
                }
            }
        }
        return violations;
    }
}
