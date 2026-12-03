package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.orchestrator.engine.Gate;
import io.github.vineetsaharan.orchestrator.engine.GateResult;

/**
 * The brownfield promise in one check: after the change, everything that passed before still passes, and nothing was
 * quietly dropped. The system was built and tested before the change ({@code baseline-report}) and again after
 * ({@code build-report}); the after must be clean and cover at least as many tests as the before.
 */
public final class RegressionGate {

    public static final String BASELINE_REPORT = "baseline-report";

    private RegressionGate() {
    }

    public static Gate create() {
        return Gate.of("no-regression", context -> {
            var before = context.artifacts().latest(BASELINE_REPORT).flatMap(a -> BuildReports.testTotals(a.content()));
            var after = context.artifacts().latest(SdlcWorkflows.BUILD_REPORT).flatMap(a -> BuildReports.testTotals(a.content()));
            if (before.isEmpty()) {
                return GateResult.fail("the baseline was never tested, so a regression cannot be ruled out");
            }
            if (!before.get().clean()) {
                return GateResult.fail("the baseline itself was not clean (" + before.get().line() + "); fix it before changing it");
            }
            if (after.isEmpty()) {
                return GateResult.fail("the changed system has no test results");
            }
            if (!after.get().clean()) {
                return GateResult.fail("tests fail after the change (" + after.get().line() + ")");
            }
            if (after.get().run() < before.get().run()) {
                return GateResult.fail("fewer tests ran after the change (" + after.get().run() + ") than before ("
                        + before.get().run() + "); tests must not be dropped");
            }
            return GateResult.pass();
        });
    }
}
