package io.github.vineetsaharan.orchestrator.policy;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

public record PolicyReport(List<Violation> violations) {

    public PolicyReport {
        violations = List.copyOf(violations);
    }

    public boolean clean() {
        return violations.isEmpty();
    }

    /** The strictest severity present, if any. */
    public Optional<Severity> strictest() {
        return violations.stream().map(Violation::severity).max(Comparator.naturalOrder());
    }

    public List<Violation> withSeverity(Severity severity) {
        return violations.stream().filter(v -> v.severity() == severity).toList();
    }

    /** One line per violation of the strictest severity, suitable for a gate message. */
    public String summary() {
        Optional<Severity> strictest = strictest();
        if (strictest.isEmpty()) {
            return "";
        }
        return withSeverity(strictest.get()).stream().map(Violation::toString).collect(Collectors.joining("; "));
    }
}
