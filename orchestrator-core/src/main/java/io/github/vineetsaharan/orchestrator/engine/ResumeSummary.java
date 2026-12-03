package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.util.Set;

/**
 * What resuming a run decided.
 *
 * @param kept         nodes that had already finished and are not run again
 * @param rerun        nodes that were in flight, failed or cancelled and will run again from the start
 * @param planReplayed nodes that earlier, human-approved plan extensions had added, put back into the plan
 */
public record ResumeSummary(Set<NodeId> kept, Set<NodeId> rerun, Set<NodeId> planReplayed) {

    public ResumeSummary {
        kept = Set.copyOf(kept);
        rerun = Set.copyOf(rerun);
        planReplayed = Set.copyOf(planReplayed);
    }
}
