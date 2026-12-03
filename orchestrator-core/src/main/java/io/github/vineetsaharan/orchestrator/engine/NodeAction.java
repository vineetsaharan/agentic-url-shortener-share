package io.github.vineetsaharan.orchestrator.engine;

import java.util.List;

/** The work a node performs: usually an agent call. Throwing counts as a failed attempt. */
@FunctionalInterface
public interface NodeAction {

    List<ProducedArtifact> execute(NodeContext context) throws Exception;
}
