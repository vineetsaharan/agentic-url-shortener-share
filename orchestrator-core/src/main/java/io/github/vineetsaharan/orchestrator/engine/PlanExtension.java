package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeSpec;

import java.util.List;
import java.util.stream.Collectors;

/**
 * New nodes to splice into a running plan. Existing nodes are never changed: an extension can only add work after
 * what already exists. The engine validates it, shows it to the approver when the proposing node needs approval, and
 * applies it only if the node is accepted.
 *
 * @param reason why the plan grows, recorded in the audit log as the decision lineage
 */
public record PlanExtension(String reason, List<NodeSpec> specs, List<NodeBinding> bindings) {

    public PlanExtension {
        specs = List.copyOf(specs);
        bindings = List.copyOf(bindings);
    }

    public boolean isEmpty() {
        return specs.isEmpty();
    }

    /** One line per added node, for the approver and the audit log. */
    public String describe() {
        return specs.stream()
                .map(spec -> "+ " + spec.id() + (spec.highImpact() ? " [high-impact]" : "") + " after " + spec.dependsOn()
                        + (spec.description().isBlank() ? "" : ": " + spec.description()))
                .collect(Collectors.joining("\n"));
    }
}
