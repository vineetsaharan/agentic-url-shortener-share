package io.github.vineetsaharan.orchestrator.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable, validated dependency graph of a workflow.
 *
 * <p>Validation happens once, in {@link Builder#build()}: ids are unique, every dependency exists,
 * no node depends on itself, and there are no cycles. Iteration order is deterministic
 * (insertion order breaks ties), so runs and reports are reproducible.
 */
public final class WorkflowGraph {

    private final Map<NodeId, NodeSpec> nodes;
    private final Map<NodeId, Set<NodeId>> dependents;
    private final List<NodeId> topologicalOrder;

    private WorkflowGraph(Map<NodeId, NodeSpec> nodes, Map<NodeId, Set<NodeId>> dependents,
                          List<NodeId> topologicalOrder) {
        this.nodes = Collections.unmodifiableMap(nodes);
        this.dependents = Collections.unmodifiableMap(dependents);
        this.topologicalOrder = List.copyOf(topologicalOrder);
    }

    public static Builder builder() {
        return new Builder();
    }

    public NodeSpec node(NodeId id) {
        NodeSpec spec = nodes.get(id);
        if (spec == null) {
            throw new IllegalArgumentException("Unknown node: " + id);
        }
        return spec;
    }

    public boolean contains(NodeId id) {
        return nodes.containsKey(id);
    }

    /** All node ids in a valid execution order: every node appears after all of its dependencies. */
    public List<NodeId> topologicalOrder() {
        return topologicalOrder;
    }

    public Set<NodeId> dependenciesOf(NodeId id) {
        return node(id).dependsOn();
    }

    /** Nodes that depend directly on {@code id}. */
    public Set<NodeId> dependentsOf(NodeId id) {
        node(id);
        return dependents.get(id);
    }

    /** Nodes with no dependencies: the entry points of the workflow. */
    public Set<NodeId> roots() {
        Set<NodeId> roots = new LinkedHashSet<>();
        for (NodeId id : topologicalOrder) {
            if (nodes.get(id).dependsOn().isEmpty()) {
                roots.add(id);
            }
        }
        return roots;
    }

    /**
     * Every node that depends on {@code id}, directly or transitively, in topological order.
     * Used to find the work that becomes stale when {@code id}'s output changes.
     */
    public List<NodeId> downstreamOf(NodeId id) {
        node(id);
        Set<NodeId> reached = new LinkedHashSet<>();
        Deque<NodeId> queue = new ArrayDeque<>(dependents.get(id));
        while (!queue.isEmpty()) {
            NodeId next = queue.poll();
            if (reached.add(next)) {
                queue.addAll(dependents.get(next));
            }
        }
        List<NodeId> ordered = new ArrayList<>();
        for (NodeId candidate : topologicalOrder) {
            if (reached.contains(candidate)) {
                ordered.add(candidate);
            }
        }
        return ordered;
    }

    public int size() {
        return nodes.size();
    }

    /**
     * A new graph with {@code extra} nodes added after the existing ones. Existing nodes keep their ids and
     * dependencies; the result is validated like any other graph (unknown dependencies and cycles are rejected).
     */
    public WorkflowGraph extendedWith(List<NodeSpec> extra) {
        Builder builder = builder();
        topologicalOrder.forEach(id -> builder.node(nodes.get(id)));
        extra.forEach(builder::node);
        return builder.build();
    }

    public static final class Builder {

        private final Map<NodeId, NodeSpec> nodes = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder node(NodeSpec spec) {
            if (nodes.putIfAbsent(spec.id(), spec) != null) {
                throw new InvalidGraphException("Duplicate node id: " + spec.id());
            }
            return this;
        }

        public Builder node(String id, String description, boolean highImpact, String... dependsOn) {
            Set<NodeId> deps = new LinkedHashSet<>();
            for (String dep : dependsOn) {
                deps.add(NodeId.of(dep));
            }
            return node(new NodeSpec(NodeId.of(id), description, deps, highImpact));
        }

        public WorkflowGraph build() {
            if (nodes.isEmpty()) {
                throw new InvalidGraphException("A workflow needs at least one node");
            }
            Map<NodeId, Set<NodeId>> dependents = new LinkedHashMap<>();
            nodes.keySet().forEach(id -> dependents.put(id, new LinkedHashSet<>()));

            for (NodeSpec spec : nodes.values()) {
                for (NodeId dep : spec.dependsOn()) {
                    if (dep.equals(spec.id())) {
                        throw new InvalidGraphException("Node depends on itself: " + dep);
                    }
                    if (!nodes.containsKey(dep)) {
                        throw new InvalidGraphException(
                                "Node " + spec.id() + " depends on unknown node " + dep);
                    }
                    dependents.get(dep).add(spec.id());
                }
            }

            List<NodeId> order = sort(dependents);
            Map<NodeId, Set<NodeId>> frozen = new LinkedHashMap<>();
            dependents.forEach((id, set) -> frozen.put(id, Collections.unmodifiableSet(set)));
            return new WorkflowGraph(new LinkedHashMap<>(nodes), frozen, order);
        }

        /** Kahn's algorithm; whatever is left over after it finishes is part of, or behind, a cycle. */
        private List<NodeId> sort(Map<NodeId, Set<NodeId>> dependents) {
            Map<NodeId, Integer> remaining = new HashMap<>();
            nodes.forEach((id, spec) -> remaining.put(id, spec.dependsOn().size()));

            Deque<NodeId> ready = new ArrayDeque<>();
            for (NodeId id : nodes.keySet()) {
                if (remaining.get(id) == 0) {
                    ready.add(id);
                }
            }

            List<NodeId> order = new ArrayList<>();
            while (!ready.isEmpty()) {
                NodeId id = ready.poll();
                order.add(id);
                for (NodeId dependent : dependents.get(id)) {
                    if (remaining.merge(dependent, -1, Integer::sum) == 0) {
                        ready.add(dependent);
                    }
                }
            }

            if (order.size() != nodes.size()) {
                List<NodeId> stuck = new ArrayList<>(nodes.keySet());
                stuck.removeAll(order);
                throw new InvalidGraphException("Dependency cycle involving: " + stuck);
            }
            return order;
        }
    }
}
