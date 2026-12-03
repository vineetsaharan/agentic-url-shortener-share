package io.github.vineetsaharan.orchestrator.policy.rules;

import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.policy.Category;
import io.github.vineetsaharan.orchestrator.policy.PolicyRule;
import io.github.vineetsaharan.orchestrator.policy.Severity;
import io.github.vineetsaharan.orchestrator.policy.Violation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * SEC-003: Java sources must not use constructs that are almost never right in this service: OS command
 * execution, Java deserialization, reflective class loading, weak hashes, SQL built by string concatenation.
 * This is a fast first filter, not a replacement for a real static analyser; the CI pipeline runs CodeQL.
 */
public final class UnsafeCodePatternsRule implements PolicyRule {

    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>();

    static {
        PATTERNS.put("OS command execution",
                Pattern.compile("Runtime\\s*\\.\\s*getRuntime\\s*\\(\\s*\\)\\s*\\.\\s*exec|new\\s+ProcessBuilder"));
        PATTERNS.put("Java deserialization", Pattern.compile("new\\s+ObjectInputStream"));
        PATTERNS.put("reflective class loading", Pattern.compile("Class\\s*\\.\\s*forName\\s*\\("));
        PATTERNS.put("weak hash algorithm",
                Pattern.compile("MessageDigest\\s*\\.\\s*getInstance\\s*\\(\\s*\"(?:MD5|SHA-?1)\"", Pattern.CASE_INSENSITIVE));
        PATTERNS.put("SQL built by string concatenation",
                Pattern.compile("\"\\s*(?:select|insert|update|delete)\\b[^\"]*\"\\s*\\+", Pattern.CASE_INSENSITIVE));
    }

    @Override
    public String id() {
        return "SEC-003";
    }

    @Override
    public Category category() {
        return Category.SECURITY;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (ProducedArtifact artifact : context.outputs()) {
            if (!artifact.name().endsWith(".java")) {
                continue;
            }
            PATTERNS.forEach((kind, pattern) -> {
                if (pattern.matcher(artifact.content()).find()) {
                    violations.add(new Violation(id(), category(), Severity.BLOCK, artifact.name(),
                            "unsafe construct in '" + artifact.name() + "': " + kind));
                }
            });
        }
        return violations;
    }
}
