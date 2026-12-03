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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SEC-001: no credentials in generated artifacts. CRITICAL, because a secret that reaches the artifact
 * store, a log or a repository has already leaked and the right response is to halt and rotate, not retry.
 * The message names the kind of secret but never the value.
 */
public final class NoSecretsRule implements PolicyRule {

    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>();

    static {
        PATTERNS.put("AWS access key id", Pattern.compile("\\bAKIA[0-9A-Z]{16}\\b"));
        PATTERNS.put("private key", Pattern.compile("-----BEGIN (?:[A-Z]+ )?PRIVATE KEY-----"));
        PATTERNS.put("GitHub token", Pattern.compile("\\bgh[pousr]_[A-Za-z0-9]{36,}\\b"));
        PATTERNS.put("API key", Pattern.compile("\\bsk-[A-Za-z0-9_\\-]{20,}\\b"));
        PATTERNS.put("JSON web token", Pattern.compile(
                "\\beyJ[A-Za-z0-9_\\-]{10,}\\.eyJ[A-Za-z0-9_\\-]{10,}\\.[A-Za-z0-9_\\-]{10,}\\b"));
    }

    /** key = "literal" or key: unquoted-value-at-end-of-line; deliberately does not match code like token = tokenService.get(). */
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?im)\\b(?:api[_-]?key|secret|password|passwd|token)\\b[\"']?\\s*[:=]\\s*"
                    + "(?:\"([^\"\\s]{12,})\"|'([^'\\s]{12,})'|([A-Za-z0-9/+_\\-]{12,})[ \\t]*$)");

    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)^(?:changeme|change-me|example|your|xxx|placeholder|dummy|sample|test|<|\\$\\{|\\{\\{).*");

    @Override
    public String id() {
        return "SEC-001";
    }

    @Override
    public Category category() {
        return Category.SECURITY;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (ProducedArtifact artifact : context.outputs()) {
            PATTERNS.forEach((kind, pattern) -> {
                if (pattern.matcher(artifact.content()).find()) {
                    violations.add(violation(artifact, kind));
                }
            });
            Matcher assignment = ASSIGNMENT.matcher(artifact.content());
            while (assignment.find()) {
                String value = firstNonNull(assignment.group(1), assignment.group(2), assignment.group(3));
                if (!PLACEHOLDER.matcher(value).matches()) {
                    violations.add(violation(artifact, "hard-coded credential"));
                    break;
                }
            }
        }
        return violations;
    }

    private Violation violation(ProducedArtifact artifact, String kind) {
        return new Violation(id(), category(), Severity.CRITICAL, artifact.name(),
                "possible " + kind + " in artifact '" + artifact.name() + "' (value withheld)");
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return "";
    }
}
