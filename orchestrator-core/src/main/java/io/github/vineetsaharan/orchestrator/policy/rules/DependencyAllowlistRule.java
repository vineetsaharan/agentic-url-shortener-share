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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SEC-004: supply-chain control. A generated {@code pom.xml} may only depend on groups on the allowlist, so
 * an agent cannot quietly pull in an unvetted library. Group ids match by prefix ({@code org.springframework}
 * also allows {@code org.springframework.boot}).
 */
public final class DependencyAllowlistRule implements PolicyRule {

    private static final Pattern DEPENDENCY_GROUP =
            Pattern.compile("<dependency>\\s*<groupId>\\s*([^<\\s]+)\\s*</groupId>");

    private final Set<String> allowedGroupPrefixes;

    public DependencyAllowlistRule(Set<String> allowedGroupPrefixes) {
        this.allowedGroupPrefixes = Set.copyOf(allowedGroupPrefixes);
    }

    @Override
    public String id() {
        return "SEC-004";
    }

    @Override
    public Category category() {
        return Category.SECURITY;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (ProducedArtifact artifact : context.outputs()) {
            if (!artifact.name().endsWith("pom.xml")) {
                continue;
            }
            Matcher matcher = DEPENDENCY_GROUP.matcher(artifact.content());
            while (matcher.find()) {
                String group = matcher.group(1);
                if (allowedGroupPrefixes.stream().noneMatch(group::startsWith)) {
                    violations.add(new Violation(id(), category(), Severity.BLOCK, artifact.name(),
                            "dependency group '" + group + "' in '" + artifact.name() + "' is not on the allowlist"));
                }
            }
        }
        return violations;
    }
}
