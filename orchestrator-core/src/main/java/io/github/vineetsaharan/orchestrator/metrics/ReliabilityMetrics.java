package io.github.vineetsaharan.orchestrator.metrics;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reliability figures for one or more runs, all derived from the audit log.
 *
 * @param successRate       succeeded runs / finished runs; 0 when nothing has finished
 * @param nodeExecutions    how many times a node was started (first starts and stale re-runs)
 * @param retries           failed attempts that were followed by another attempt
 * @param retryRate         retries / node executions
 * @param rollbackRate      rollbacks / node executions
 * @param mttr              mean time from a node's first failure to its eventual success, over nodes that
 *                          recovered; null when none did. Includes any human review time in between.
 * @param endToEndLatency   run start to run finish
 * @param activeLatency     end-to-end latency minus the time the run was held up by a person: something was waiting for an
 *                          approval or an answer and no step was working. Overlapping waits are counted once.
 * @param approvalWait      time nodes spent waiting for approval, summed over all nodes; steps wait side by side, so this can
 *                          be longer than the run itself
 * @param gateFailuresByGate how often each gate failed or escalated
 * @param averageNodeDuration mean time per node from first start to success, excluding approval waits
 */
public record ReliabilityMetrics(
        int runsStarted, int runsSucceeded, int runsFailed, int runsStopped, double successRate,
        int nodeExecutions, int attempts, int failedAttempts, int retries, double retryRate,
        int rollbacks, double rollbackRate, int fallbacksUsed,
        int approvalsGranted, int approvalsRejected, int approvalsEscalated, int safeStops,
        Duration mttr, int recoveries,
        LatencyStats endToEndLatency, LatencyStats activeLatency, Duration approvalWait,
        Map<String, Integer> gateFailuresByGate, Map<String, Duration> averageNodeDuration) {

    /** The two maps are copied, in the order given, so the figures cannot be changed after they are computed. */
    public ReliabilityMetrics {
        gateFailuresByGate = Collections.unmodifiableMap(new LinkedHashMap<>(gateFailuresByGate));
        averageNodeDuration = Collections.unmodifiableMap(new LinkedHashMap<>(averageNodeDuration));
    }
}
