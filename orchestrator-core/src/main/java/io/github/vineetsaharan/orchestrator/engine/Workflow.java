package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A graph plus the binding of every node in it. Construction fails if any node has no binding or vice versa. */
public final class Workflow {

    private final WorkflowGraph graph;
    private final Map<NodeId, NodeBinding> bindings = new LinkedHashMap<>();

    public Workflow(WorkflowGraph graph, List<NodeBinding> nodeBindings) {
        this.graph = graph;
        for (NodeBinding binding : nodeBindings) {
            if (!graph.contains(binding.id())) {
                throw new IllegalArgumentException("Binding for unknown node " + binding.id());
            }
            if (bindings.put(binding.id(), binding) != null) {
                throw new IllegalArgumentException("Duplicate binding for node " + binding.id());
            }
        }
        for (NodeId id : graph.topologicalOrder()) {
            if (!bindings.containsKey(id)) {
                throw new IllegalArgumentException("No binding for node " + id);
            }
        }
    }

    public WorkflowGraph graph() {
        return graph;
    }

    public NodeBinding binding(NodeId id) {
        return bindings.get(id);
    }

    /** A new workflow with the extension's nodes added; this one is unchanged. */
    public Workflow extendedWith(PlanExtension extension) {
        List<NodeBinding> all = new ArrayList<>(bindings.values());
        all.addAll(extension.bindings());
        return new Workflow(graph.extendedWith(extension.specs()), all);
    }
}
