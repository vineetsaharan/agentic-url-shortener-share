package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.cli.Reviewer;

import java.util.Map;

/**
 * The reviewer for runs started through the API. It never decides anything: it only hands the run's live session to the
 * service, so that approvals and answers arrive through authenticated calls from named people.
 */
final class ApiReviewer implements Reviewer {

    private final ManagedRun run;

    ApiReviewer(ManagedRun run) {
        this.run = run;
    }

    @Override
    public void attach(Session session) {
        // Who asked for this run belongs in the tamper-evident trail, not only in the service's memory.
        if (run.resumedBy == null) {
            session.audit().append(session.runId(), "RUN_REQUESTED", null, run.startedBy, Map.of("scenario", run.scenario));
        } else {
            session.audit().append(session.runId(), "RUN_RESUME_REQUESTED", null, run.resumedBy,
                    Map.of("scenario", run.scenario, "started_by", run.startedBy));
        }
        run.session = session;
        run.ready.complete(null);
    }

    @Override
    public void close() {
        // nothing to release: no thread is kept for waiting
    }
}
