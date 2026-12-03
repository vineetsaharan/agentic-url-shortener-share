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
import java.util.regex.Pattern;

/**
 * SEC-002: file-like artifacts must stay inside the sandbox workspace. Absolute paths and {@code ..}
 * segments are an escape attempt (CRITICAL); a relative path outside the allowed prefixes is a mistake (BLOCK).
 * Only artifact names that look like paths (contain a slash) are checked.
 */
public final class PathContainmentRule implements PolicyRule {

    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:.*");

    private final Set<String> allowedPrefixes;

    public PathContainmentRule(Set<String> allowedPrefixes) {
        this.allowedPrefixes = Set.copyOf(allowedPrefixes);
    }

    @Override
    public String id() {
        return "SEC-002";
    }

    @Override
    public Category category() {
        return Category.SECURITY;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (ProducedArtifact artifact : context.outputs()) {
            String name = artifact.name().replace('\\', '/');
            if (!name.contains("/")) {
                continue;
            }
            boolean escapes = name.startsWith("/") || DRIVE.matcher(name).matches()
                    || List.of(name.split("/")).contains("..");
            if (escapes) {
                violations.add(new Violation(id(), category(), Severity.CRITICAL, artifact.name(),
                        "artifact '" + artifact.name() + "' escapes the workspace (absolute path or '..')"));
            } else if (!allowedPrefixes.isEmpty() && allowedPrefixes.stream().noneMatch(name::startsWith)) {
                violations.add(new Violation(id(), category(), Severity.BLOCK, artifact.name(),
                        "artifact '" + artifact.name() + "' is outside the allowed locations " + allowedPrefixes));
            }
        }
        return violations;
    }
}
