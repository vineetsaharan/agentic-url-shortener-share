package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.orchestrator.audit.AuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.ClarificationBroker;
import io.github.vineetsaharan.orchestrator.run.WorkflowRun;

import java.io.PrintStream;

/**
 * The party that answers approval requests and questions during a run. Implementations decide how a human is asked; the
 * engine itself never approves or answers anything.
 */
public interface Reviewer extends AutoCloseable {

    /** Lets the reviewer stop the run, for example when a human types "stop". */
    @FunctionalInterface
    interface RunControl {
        void stop(String reason, String actor);
    }

    record Session(String runId, ApprovalBroker broker, ClarificationBroker clarifications, AuditLog audit,
                   RunControl control, PrintStream out, WorkflowRun run) { }

    /** Starts answering requests for the run; returns immediately. */
    void attach(Session session);

    @Override
    void close();
}
