package io.github.vineetsaharan.orchestrator;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.PlanContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.metrics.LatencyStats;
import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Records that look immutable must be. Static analysis found collections handed out as they were received, so whoever built a
 * report could change it later and whoever read it could change it for everyone else.
 */
class DefensiveCopyTest {

    private static final Instant T = Instant.parse("2026-10-24T12:00:00Z");

    @Test
    void aRunReportKeepsItsNodeStatesInOrderAndCannotBeChangedFromEitherSide() {
        Map<NodeId, NodeState> source = new LinkedHashMap<>();
        source.put(NodeId.of("b"), NodeState.SUCCEEDED);
        source.put(NodeId.of("a"), NodeState.FAILED);
        RunReport report = new RunReport("r", RunStatus.FAILED, "x", source, T, T);

        source.put(NodeId.of("c"), NodeState.SUCCEEDED);
        source.put(NodeId.of("a"), NodeState.SUCCEEDED);

        assertThat(report.nodeStates()).as("later changes to the source do not reach the report").hasSize(2)
                .containsEntry(NodeId.of("a"), NodeState.FAILED);
        assertThat(report.nodeStates().keySet()).as("order is kept").extracting(NodeId::value).containsExactly("b", "a");
        assertThatThrownBy(() -> report.nodeStates().put(NodeId.of("z"), NodeState.SUCCEEDED))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void theOutputsOfAGateOrPlannerContextAreACopy() {
        InMemoryArtifactStore store = new InMemoryArtifactStore(Clock.systemUTC());
        List<ProducedArtifact> outputs = new ArrayList<>(List.of(ProducedArtifact.of("a", "1")));

        GateContext gate = new GateContext("r", NodeId.of("n"), store, outputs);
        PlanContext plan = new PlanContext("r", NodeId.of("n"), store, outputs);
        outputs.add(ProducedArtifact.of("b", "2"));

        assertThat(gate.outputs()).hasSize(1);
        assertThat(plan.outputs()).hasSize(1);
        assertThatThrownBy(() -> gate.outputs().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> plan.outputs().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void reliabilityMetricsCannotBeChangedAfterTheyAreComputed() {
        Map<String, Integer> failures = new LinkedHashMap<>();
        failures.put("policy", 2);
        failures.put("evidence", 1);
        Map<String, Duration> durations = new LinkedHashMap<>();
        durations.put("design", Duration.ofSeconds(3));
        LatencyStats none = LatencyStats.of(List.of());

        ReliabilityMetrics metrics = new ReliabilityMetrics(1, 1, 0, 0, 1.0, 1, 1, 0, 0, 0.0, 0, 0.0, 0, 0, 0, 0, 0,
                null, 0, none, none, Duration.ZERO, failures, durations);
        failures.put("late", 9);
        durations.clear();

        assertThat(metrics.gateFailuresByGate().keySet()).containsExactly("policy", "evidence");
        assertThat(metrics.averageNodeDuration()).containsKey("design");
        assertThatThrownBy(() -> metrics.gateFailuresByGate().put("x", 1)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> metrics.averageNodeDuration().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
}
