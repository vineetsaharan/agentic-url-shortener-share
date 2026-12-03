package io.github.vineetsaharan.orchestrator.run;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

public class IllegalTransitionException extends RuntimeException {

    public IllegalTransitionException(NodeId node, NodeState from, NodeState to) {
        super("Illegal transition for node " + node + ": " + from + " -> " + to);
    }
}
