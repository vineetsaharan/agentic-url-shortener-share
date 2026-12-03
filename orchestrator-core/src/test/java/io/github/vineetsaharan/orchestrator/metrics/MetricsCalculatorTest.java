package io.github.vineetsaharan.orchestrator.metrics;

import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsCalculatorTest {

    private static final Instant T0 = Instant.parse("2026-10-24T12:00:00Z");

    private final List<AuditRecord> records = new ArrayList<>();

    private void event(String run, String type, String node, long seconds, String... kv) {
        Map<String, String> data = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            data.put(kv[i], kv[i + 1]);
        }
        records.add(new AuditRecord(records.size(), T0.plusSeconds(seconds), run, type, node, "test", data, "", ""));
    }

    private void transition(String run, String node, long seconds, String from, String to) {
        event(run, "NODE_TRANSITION", node, seconds, "from", from, "to", to, "reason", "");
    }

    /**
     * run-1 (20s, succeeded): node a fails once at +2s and succeeds at +5s; node b waits 10s for a human.
     * run-2 (4s, stopped): node c fails for good, is rolled back, and the run is safe-stopped.
     */
    private void twoRuns() {
        event("run-1", "RUN_STARTED", null, 0);
        transition("run-1", "a", 1, "READY", "RUNNING");
        event("run-1", "ATTEMPT_STARTED", "a", 1);
        transition("run-1", "a", 2, "RUNNING", "FAILED");
        event("run-1", "ATTEMPT_FAILED", "a", 2);
        transition("run-1", "a", 2, "FAILED", "RETRYING");
        transition("run-1", "a", 3, "RETRYING", "RUNNING");
        event("run-1", "ATTEMPT_STARTED", "a", 3);
        transition("run-1", "a", 5, "RUNNING", "SUCCEEDED");
        transition("run-1", "b", 5, "READY", "RUNNING");
        event("run-1", "ATTEMPT_STARTED", "b", 5);
        event("run-1", "GATE_FAILED", "b", 5, "gate", "policy", "phase", "exit");
        event("run-1", "APPROVAL_ESCALATED", "b", 5, "gate", "policy");
        transition("run-1", "b", 6, "RUNNING", "AWAITING_APPROVAL");
        event("run-1", "APPROVAL_GRANTED", "b", 16);
        transition("run-1", "b", 16, "AWAITING_APPROVAL", "SUCCEEDED");
        event("run-1", "RUN_FINISHED", null, 20, "status", "SUCCEEDED");

        event("run-2", "RUN_STARTED", null, 0);
        transition("run-2", "c", 1, "READY", "RUNNING");
        event("run-2", "ATTEMPT_STARTED", "c", 1);
        transition("run-2", "c", 2, "RUNNING", "FAILED");
        event("run-2", "ATTEMPT_FAILED", "c", 2);
        event("run-2", "ROLLBACK_PERFORMED", "c", 3);
        transition("run-2", "c", 3, "FAILED", "ROLLED_BACK");
        event("run-2", "FALLBACK_USED", "c", 3);
        event("run-2", "SAFE_STOP", null, 4);
        event("run-2", "RUN_FINISHED", null, 4, "status", "STOPPED");
    }

    @Test
    void runOutcomesAndSuccessRate() {
        twoRuns();

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.runsStarted()).isEqualTo(2);
        assertThat(metrics.runsSucceeded()).isEqualTo(1);
        assertThat(metrics.runsStopped()).isEqualTo(1);
        assertThat(metrics.runsFailed()).isZero();
        assertThat(metrics.successRate()).isEqualTo(0.5);
        assertThat(metrics.safeStops()).isEqualTo(1);
    }

    @Test
    void retryRollbackAndFallbackFrequencies() {
        twoRuns();

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.nodeExecutions()).isEqualTo(3);
        assertThat(metrics.attempts()).isEqualTo(4);
        assertThat(metrics.failedAttempts()).isEqualTo(2);
        assertThat(metrics.retries()).isEqualTo(1);
        assertThat(metrics.retryRate()).isCloseTo(1.0 / 3, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(metrics.rollbacks()).isEqualTo(1);
        assertThat(metrics.rollbackRate()).isCloseTo(1.0 / 3, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(metrics.fallbacksUsed()).isEqualTo(1);
    }

    @Test
    void mttrIsTimeFromFirstFailureToEventualSuccess() {
        twoRuns();

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.recoveries()).isEqualTo(1);
        assertThat(metrics.mttr()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void mttrIsAbsentWhenNothingRecovered() {
        event("run-1", "RUN_STARTED", null, 0);
        transition("run-1", "a", 1, "READY", "RUNNING");
        transition("run-1", "a", 2, "RUNNING", "FAILED");
        event("run-1", "RUN_FINISHED", null, 3, "status", "FAILED");

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.mttr()).isNull();
        assertThat(metrics.recoveries()).isZero();
        assertThat(metrics.runsFailed()).isEqualTo(1);
    }

    @Test
    void latencySeparatesTotalTimeFromTimeWaitingForHumans() {
        twoRuns();

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.endToEndLatency().count()).isEqualTo(2);
        assertThat(metrics.endToEndLatency().mean()).isEqualTo(Duration.ofSeconds(12));
        assertThat(metrics.endToEndLatency().max()).isEqualTo(Duration.ofSeconds(20));
        assertThat(metrics.endToEndLatency().p95()).isEqualTo(Duration.ofSeconds(20));
        assertThat(metrics.approvalWait()).isEqualTo(Duration.ofSeconds(10));
        assertThat(metrics.activeLatency().max()).isEqualTo(Duration.ofSeconds(10));
        assertThat(metrics.activeLatency().mean()).isEqualTo(Duration.ofSeconds(7));
    }

    @Test
    void approvalsThatWaitAtTheSameTimeAreSubtractedFromLatencyOnce() {
        event("run-1", "RUN_STARTED", null, 0);
        for (String node : List.of("a", "b", "c")) {
            transition("run-1", node, 1, "READY", "RUNNING");
        }
        for (String node : List.of("a", "b", "c")) {
            transition("run-1", node, 2, "RUNNING", "AWAITING_APPROVAL");
        }
        transition("run-1", "a", 10, "AWAITING_APPROVAL", "SUCCEEDED");
        transition("run-1", "b", 11, "AWAITING_APPROVAL", "SUCCEEDED");
        transition("run-1", "c", 12, "AWAITING_APPROVAL", "SUCCEEDED");
        event("run-1", "RUN_FINISHED", null, 15, "status", "SUCCEEDED");

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.approvalWait()).isEqualTo(Duration.ofSeconds(27));
        assertThat(metrics.activeLatency().max()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void timeWhenAnotherStepKeepsWorkingIsNotCountedAsWaitingForAPerson() {
        event("run-1", "RUN_STARTED", null, 0);
        transition("run-1", "a", 0, "READY", "RUNNING");
        transition("run-1", "build", 0, "READY", "RUNNING");
        transition("run-1", "a", 1, "RUNNING", "AWAITING_APPROVAL");
        transition("run-1", "build", 8, "RUNNING", "SUCCEEDED");
        transition("run-1", "a", 10, "AWAITING_APPROVAL", "SUCCEEDED");
        event("run-1", "RUN_FINISHED", null, 10, "status", "SUCCEEDED");

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.activeLatency().max()).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void timeSpentWaitingForAnswersToQuestionsIsWaitingForAPerson() {
        event("run-1", "RUN_STARTED", null, 0);
        transition("run-1", "clarify", 0, "READY", "RUNNING");
        event("run-1", "CLARIFICATION_REQUESTED", "clarify", 1);
        event("run-1", "CLARIFICATION_ANSWERED", "clarify", 31);
        transition("run-1", "clarify", 32, "RUNNING", "SUCCEEDED");
        event("run-1", "RUN_FINISHED", null, 32, "status", "SUCCEEDED");

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.activeLatency().max()).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void nodeDurationsExcludeApprovalWaits() {
        twoRuns();

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.averageNodeDuration())
                .containsEntry("a", Duration.ofSeconds(4))
                .containsEntry("b", Duration.ofSeconds(1))
                .doesNotContainKey("c");
    }

    @Test
    void approvalsAndGateFailuresAreCounted() {
        twoRuns();
        event("run-3", "APPROVAL_REJECTED", "x", 1);

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.approvalsGranted()).isEqualTo(1);
        assertThat(metrics.approvalsRejected()).isEqualTo(1);
        assertThat(metrics.approvalsEscalated()).isEqualTo(1);
        assertThat(metrics.gateFailuresByGate()).containsEntry("policy", 2);
    }

    @Test
    void emptyLogGivesZeroedMetricsInsteadOfDividingByZero() {
        ReliabilityMetrics metrics = MetricsCalculator.compute(List.of());

        assertThat(metrics.successRate()).isZero();
        assertThat(metrics.retryRate()).isZero();
        assertThat(metrics.rollbackRate()).isZero();
        assertThat(metrics.endToEndLatency().count()).isZero();
        assertThat(metrics.mttr()).isNull();
    }

    @Test
    void staleReRunsCountAsNewExecutionsAndDoNotInheritOldFailures() {
        event("run-1", "RUN_STARTED", null, 0);
        transition("run-1", "a", 1, "READY", "RUNNING");
        transition("run-1", "a", 2, "RUNNING", "FAILED");
        transition("run-1", "a", 2, "FAILED", "RETRYING");
        transition("run-1", "a", 3, "RETRYING", "RUNNING");
        transition("run-1", "a", 4, "RUNNING", "SUCCEEDED");
        transition("run-1", "a", 10, "SUCCEEDED", "STALE");
        transition("run-1", "a", 10, "STALE", "READY");
        transition("run-1", "a", 11, "READY", "RUNNING");
        transition("run-1", "a", 12, "RUNNING", "SUCCEEDED");

        ReliabilityMetrics metrics = MetricsCalculator.compute(records);

        assertThat(metrics.nodeExecutions()).isEqualTo(2);
        assertThat(metrics.recoveries()).isEqualTo(1);
        assertThat(metrics.averageNodeDuration()).containsEntry("a", Duration.ofSeconds(2));
    }

    @Test
    void latencyStatsUseNearestRankForP95() {
        List<Duration> samples = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            samples.add(Duration.ofSeconds(i));
        }

        LatencyStats stats = LatencyStats.of(samples);

        assertThat(stats.p95()).isEqualTo(Duration.ofSeconds(19));
        assertThat(stats.max()).isEqualTo(Duration.ofSeconds(20));
        assertThat(stats.mean()).isEqualTo(Duration.ofMillis(10500));
    }
}
