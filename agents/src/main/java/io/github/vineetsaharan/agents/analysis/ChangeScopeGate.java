package io.github.vineetsaharan.agents.analysis;

import io.github.vineetsaharan.agents.agent.AgentDefinition;
import io.github.vineetsaharan.orchestrator.engine.Gate;
import io.github.vineetsaharan.orchestrator.engine.GateResult;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;

import java.util.List;

/**
 * Holds later steps to the scope the impact analysis predicted. A proposed file outside it is blocked, not because it is
 * necessarily wrong but because the plan did not account for it: either the analysis missed something (and a human should
 * widen the scope on purpose) or the agent is wandering. No impact report at all is also a block, so a brownfield change
 * can never skip the analysis.
 */
public final class ChangeScopeGate {

    public static final String IMPACT_REPORT = "impact-report";

    private ChangeScopeGate() {
    }

    public static Gate create() {
        return Gate.of("change-scope", context -> {
            var report = context.artifacts().latest(IMPACT_REPORT);
            if (report.isEmpty()) {
                return GateResult.fail("there is no impact analysis for this change, so its scope is unknown");
            }
            List<String> scope = ImpactReport.parseScope(report.get().content());
            if (scope.isEmpty()) {
                return GateResult.fail("the impact analysis defines no scope");
            }
            List<String> outside = context.outputs().stream()
                    .map(ProducedArtifact::name)
                    .filter(name -> !AgentDefinition.allows(scope, name))
                    .toList();
            if (outside.isEmpty()) {
                return GateResult.pass();
            }
            return GateResult.fail("outside the scope predicted by the impact analysis: " + String.join(", ", outside));
        });
    }
}
