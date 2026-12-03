package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.run.TransitionEvent;
import io.github.vineetsaharan.orchestrator.run.TransitionListener;
import io.github.vineetsaharan.orchestrator.run.WorkflowRun;

import java.util.ArrayList;

/**
 * Writes every node transition to the journal, along with the node's definition so the plan can be drawn later.
 * Attach it after the audit listener: the audit entry is the record of truth and should exist first.
 */
public final class JournalingTransitionListener implements TransitionListener {

    private final RunJournal journal;
    private final WorkflowRun run;

    public JournalingTransitionListener(RunJournal journal, WorkflowRun run) {
        this.journal = journal;
        this.run = run;
    }

    @Override
    public void onTransition(TransitionEvent event) {
        NodeSpec spec = run.graph().node(event.nodeId());
        journal.nodeState(event.runId(), new StoredNode(event.nodeId(), spec.description(),
                new ArrayList<>(spec.dependsOn().stream().sorted().toList()), spec.highImpact(), event.to(),
                event.reason(), event.at()));
    }
}
