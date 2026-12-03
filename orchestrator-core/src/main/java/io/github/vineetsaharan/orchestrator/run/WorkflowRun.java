package io.github.vineetsaharan.orchestrator.run;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Mutable state of one execution of a {@link WorkflowGraph}.
 *
 * <p>The run only decides <em>what may happen</em>: which nodes are ready, which transitions are legal,
 * which outputs went stale. It does not execute anything. Every method is synchronized so parallel
 * workers can report results safely, and listeners are called while the lock is held so the event
 * order always matches the order in which transitions took effect. Listeners must therefore be quick
 * and must not call back into the run from another thread.
 */
public final class WorkflowRun {

    private final String runId;
    private volatile WorkflowGraph graph;
    private final Clock clock;
    private final Map<NodeId, NodeState> states = new LinkedHashMap<>();
    private final List<TransitionListener> listeners = new CopyOnWriteArrayList<>();

    public WorkflowRun(String runId, WorkflowGraph graph, Clock clock) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("Run id must not be blank");
        }
        this.runId = runId;
        this.graph = graph;
        this.clock = clock;
        graph.topologicalOrder().forEach(id -> states.put(id, NodeState.PENDING));
    }

    public String runId() {
        return runId;
    }

    public WorkflowGraph graph() {
        return graph;
    }

    public void addListener(TransitionListener listener) {
        listeners.add(listener);
    }

    /**
     * Grows the run to a larger graph. Every existing node must be present with an identical definition, so an
     * extension can add work but never rewrite what has already been planned or done. New nodes start PENDING.
     * Returns the ids that were added.
     */
    public synchronized Set<NodeId> extend(WorkflowGraph bigger) {
        for (NodeId id : graph.topologicalOrder()) {
            if (!bigger.contains(id) || !bigger.node(id).equals(graph.node(id))) {
                throw new IllegalArgumentException("Extension would change existing node " + id);
            }
        }
        Set<NodeId> added = new LinkedHashSet<>();
        for (NodeId id : bigger.topologicalOrder()) {
            if (!states.containsKey(id)) {
                states.put(id, NodeState.PENDING);
                added.add(id);
            }
        }
        this.graph = bigger;
        return added;
    }

    /**
     * Recovery only: puts a node back in a finished state it reached before the process died, without a transition event
     * (the audit log already holds that history). Only SUCCEEDED and SKIPPED can be restored, and only on a node that has
     * not started, so recovery can never invent progress.
     */
    public synchronized void restore(NodeId id, NodeState finished) {
        if (finished != NodeState.SUCCEEDED && finished != NodeState.SKIPPED) {
            throw new IllegalArgumentException("Only SUCCEEDED and SKIPPED can be restored, not " + finished);
        }
        NodeState current = stateOf(id);
        if (current != NodeState.PENDING) {
            throw new IllegalStateException("Node " + id + " is " + current + " and cannot be restored");
        }
        states.put(id, finished);
    }

    public synchronized NodeState stateOf(NodeId id) {
        NodeState state = states.get(id);
        if (state == null) {
            throw new IllegalArgumentException("Unknown node: " + id);
        }
        return state;
    }

    public synchronized Map<NodeId, NodeState> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(states));
    }

    /**
     * Moves every node whose dependencies are all satisfied from PENDING or STALE to READY and returns
     * them. Several nodes becoming ready together is how parallel paths fan out; a node with several
     * dependencies only appears once all of them are done, which is the synchronization barrier.
     */
    public synchronized Set<NodeId> promoteReady() {
        return promoteReady(id -> true);
    }

    /**
     * Like {@link #promoteReady()}, but only considers nodes the caller says are eligible. The engine uses
     * this to keep a stale node from being restarted while its previous worker is still winding down.
     */
    public synchronized Set<NodeId> promoteReady(Predicate<NodeId> eligible) {
        Set<NodeId> promoted = new LinkedHashSet<>();
        for (NodeId id : graph.topologicalOrder()) {
            NodeState state = states.get(id);
            if ((state == NodeState.PENDING || state == NodeState.STALE) && eligible.test(id)
                    && dependenciesSatisfied(id)) {
                move(id, NodeState.READY, state == NodeState.STALE ? "re-run after upstream change" : "dependencies satisfied");
                promoted.add(id);
            }
        }
        return promoted;
    }

    public synchronized void transition(NodeId id, NodeState next, String reason) {
        NodeState current = stateOf(id);
        if (!current.canTransitionTo(next)) {
            throw new IllegalTransitionException(id, current, next);
        }
        move(id, next, reason);
    }

    /**
     * Records that the output of {@code changed} is different, so everything downstream that already ran
     * or is running on the old output is no longer valid. Nodes that have not started yet are left alone
     * because they will simply read the new output. Returns the nodes that were marked STALE.
     */
    public synchronized Set<NodeId> invalidateDownstream(NodeId changed, String reason) {
        Set<NodeId> invalidated = new LinkedHashSet<>();
        for (NodeId id : graph.downstreamOf(changed)) {
            NodeState state = states.get(id);
            if (state.canTransitionTo(NodeState.STALE)) {
                move(id, NodeState.STALE, reason);
                invalidated.add(id);
            }
        }
        return invalidated;
    }

    /** Safe-stop: cancels every node that is not already terminal. Returns the cancelled nodes. */
    public synchronized Set<NodeId> cancelAll(String reason) {
        Set<NodeId> cancelled = new LinkedHashSet<>();
        for (NodeId id : new ArrayList<>(states.keySet())) {
            NodeState state = states.get(id);
            if (!state.isTerminal() && state.canTransitionTo(NodeState.CANCELLED)) {
                move(id, NodeState.CANCELLED, reason);
                cancelled.add(id);
            }
        }
        return cancelled;
    }

    /**
     * Cancels only work that has not started (PENDING, READY, STALE). Used when a run halts after an
     * unrecoverable failure: the failed node keeps its FAILED or ROLLED_BACK state as the record of what
     * went wrong, and nodes still in flight are left to finish.
     */
    public synchronized Set<NodeId> cancelNotStarted(String reason) {
        Set<NodeId> cancelled = new LinkedHashSet<>();
        for (NodeId id : new ArrayList<>(states.keySet())) {
            NodeState state = states.get(id);
            if (state == NodeState.PENDING || state == NodeState.READY || state == NodeState.STALE) {
                move(id, NodeState.CANCELLED, reason);
                cancelled.add(id);
            }
        }
        return cancelled;
    }

    /** True when no node needs any further action. */
    public synchronized boolean isFinished() {
        return states.values().stream().allMatch(NodeState::isTerminal);
    }

    /** True when every node completed or was deliberately skipped. */
    public synchronized boolean isSuccessful() {
        return states.values().stream().allMatch(NodeState::satisfiesDependents);
    }

    private boolean dependenciesSatisfied(NodeId id) {
        return graph.dependenciesOf(id).stream().allMatch(dep -> states.get(dep).satisfiesDependents());
    }

    private void move(NodeId id, NodeState next, String reason) {
        NodeState previous = states.put(id, next);
        TransitionEvent event = new TransitionEvent(runId, id, previous, next, clock.instant(), reason);
        listeners.forEach(listener -> listener.onTransition(event));
    }
}
