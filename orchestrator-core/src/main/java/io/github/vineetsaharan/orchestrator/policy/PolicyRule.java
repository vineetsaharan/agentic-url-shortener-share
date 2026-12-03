package io.github.vineetsaharan.orchestrator.policy;

import io.github.vineetsaharan.orchestrator.engine.GateContext;

import java.util.List;

public interface PolicyRule {

    /** Stable identifier shown in audit entries and reports, e.g. {@code SEC-001}. */
    String id();

    Category category();

    /** Returns every violation found in the node's proposed outputs; an empty list means the rule is satisfied. */
    List<Violation> evaluate(GateContext context);
}
