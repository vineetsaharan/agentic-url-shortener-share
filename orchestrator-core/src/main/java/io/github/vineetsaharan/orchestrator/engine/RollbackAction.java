package io.github.vineetsaharan.orchestrator.engine;

/** Undoes the side effects of a node that failed for good, e.g. restores a workspace snapshot. */
@FunctionalInterface
public interface RollbackAction {

    void rollback(NodeContext context) throws Exception;
}
