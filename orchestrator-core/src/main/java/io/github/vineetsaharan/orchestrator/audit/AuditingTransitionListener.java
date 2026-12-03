package io.github.vineetsaharan.orchestrator.audit;

import io.github.vineetsaharan.orchestrator.run.TransitionEvent;
import io.github.vineetsaharan.orchestrator.run.TransitionListener;

import java.util.Map;

/** Writes every node state change of a run into the audit log. */
public final class AuditingTransitionListener implements TransitionListener {

    public static final String TYPE = "NODE_TRANSITION";
    private static final String ACTOR = "orchestrator";

    private final AuditLog log;

    public AuditingTransitionListener(AuditLog log) {
        this.log = log;
    }

    @Override
    public void onTransition(TransitionEvent event) {
        log.append(event.runId(), TYPE, event.nodeId().value(), ACTOR, Map.of(
                "from", event.from().name(),
                "to", event.to().name(),
                "reason", event.reason() == null ? "" : event.reason()));
    }
}
