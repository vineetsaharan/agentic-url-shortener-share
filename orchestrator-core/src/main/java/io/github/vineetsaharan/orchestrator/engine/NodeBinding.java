package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Everything the engine needs to run one node: the agent action, how to recover when it fails, and the
 * checks around it. The graph says <em>when</em> a node may run; the binding says <em>how</em>.
 *
 * @param actor            who is credited in the audit log and artifact provenance, e.g. "design-agent"
 * @param fallback         tried once after all primary attempts fail; may be null
 * @param rollback         run when the node fails for good; may be null
 * @param requiresApproval true to force human approval even when the graph does not mark the node high-impact
 * @param skipRule         when its condition holds the node is skipped instead of run; may be null
 * @param planner          after the node's output is accepted it may extend the plan; may be null
 * @param safeToRerun      true when running the node again after a crash is harmless even though it has a rollback, for
 *                         example a build that only writes ignored output. A node with a rollback that is not marked is
 *                         assumed to change the workspace, and a run interrupted inside it is not resumed automatically
 */
public record NodeBinding(NodeId id, String actor, NodeAction action, NodeAction fallback, RollbackAction rollback,
                          List<Gate> entryGates, List<Gate> exitGates, RetryPolicy retry, boolean requiresApproval,
                          SkipRule skipRule, Function<PlanContext, PlanExtension> planner, boolean safeToRerun) {

    /** A reason to skip a node, evaluated just before it would start. */
    public record SkipRule(Predicate<GateContext> condition, String reason) { }

    public NodeBinding {
        entryGates = List.copyOf(entryGates);
        exitGates = List.copyOf(exitGates);
    }

    public static Builder builder(String id, NodeAction action) {
        return new Builder(NodeId.of(id), action);
    }

    public static final class Builder {

        private final NodeId id;
        private final NodeAction action;
        private String actor;
        private NodeAction fallback;
        private RollbackAction rollback;
        private final List<Gate> entryGates = new ArrayList<>();
        private final List<Gate> exitGates = new ArrayList<>();
        private RetryPolicy retry = RetryPolicy.none();
        private boolean requiresApproval;
        private SkipRule skipRule;
        private Function<PlanContext, PlanExtension> planner;
        private boolean safeToRerun;

        private Builder(NodeId id, NodeAction action) {
            this.id = id;
            this.action = action;
            this.actor = id.value() + "-agent";
        }

        public Builder actor(String actor) {
            this.actor = actor;
            return this;
        }

        public Builder fallback(NodeAction fallback) {
            this.fallback = fallback;
            return this;
        }

        public Builder rollback(RollbackAction rollback) {
            this.rollback = rollback;
            return this;
        }

        public Builder entryGate(Gate gate) {
            entryGates.add(gate);
            return this;
        }

        public Builder exitGate(Gate gate) {
            exitGates.add(gate);
            return this;
        }

        public Builder retry(RetryPolicy retry) {
            this.retry = retry;
            return this;
        }

        public Builder requireApproval() {
            this.requiresApproval = true;
            return this;
        }

        /** Skip the node, without running it, when {@code condition} holds just before it would start. */
        public Builder skipWhen(Predicate<GateContext> condition, String reason) {
            this.skipRule = new SkipRule(condition, reason);
            return this;
        }

        /** Lets the node's accepted output extend the plan. See {@link PlanExtension}. */
        public Builder planner(Function<PlanContext, PlanExtension> planner) {
            this.planner = planner;
            return this;
        }

        /** Declares that a crash inside this node leaves nothing to undo, so a resumed run may simply run it again. */
        public Builder safeToRerun() {
            this.safeToRerun = true;
            return this;
        }

        public NodeBinding build() {
            return new NodeBinding(id, actor, action, fallback, rollback, entryGates, exitGates, retry,
                    requiresApproval, skipRule, planner, safeToRerun);
        }
    }
}
