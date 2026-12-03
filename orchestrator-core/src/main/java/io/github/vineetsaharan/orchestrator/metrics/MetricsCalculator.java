package io.github.vineetsaharan.orchestrator.metrics;

import io.github.vineetsaharan.orchestrator.audit.AuditRecord;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Computes {@link ReliabilityMetrics} from audit records. Because the audit log is hash-chained, these figures
 * are only as trustworthy as {@code AuditLog.verify()} says the log is; verify first when it matters.
 */
public final class MetricsCalculator {

    private MetricsCalculator() {
    }

    private record NodeKey(String runId, String nodeId) { }

    /** Per-node bookkeeping while replaying the log. */
    private static final class NodeTrack {
        Instant firstFailureAt;
        Instant runningSince;
        Instant approvalSince;
        Duration approvalWaitInEpisode = Duration.ZERO;
    }

    /**
     * When a run as a whole was held up by a person. Steps wait side by side, so their waits cannot be added up and taken from the
     * run's duration: the run is held up only while something waits for a person and nothing else is working, counted once.
     */
    private static final class RunClock {
        private final Set<String> working = new HashSet<>();
        private final Set<String> waiting = new HashSet<>();
        private Instant last;
        private Duration heldUp = Duration.ZERO;

        /** Accounts for the time since the previous record, then applies what this record changes. */
        void observe(AuditRecord record) {
            if (last != null && working.isEmpty() && !waiting.isEmpty()) {
                heldUp = heldUp.plus(Duration.between(last, record.timestamp()));
            }
            last = record.timestamp();
            switch (record.type()) {
                case "NODE_TRANSITION" -> {
                    String to = record.data().getOrDefault("to", "");
                    working.remove(record.nodeId());
                    waiting.remove(record.nodeId());
                    if (to.equals("RUNNING")) {
                        working.add(record.nodeId());
                    } else if (to.equals("AWAITING_APPROVAL")) {
                        waiting.add(record.nodeId());
                    }
                }
                // A step that asks questions stays RUNNING, but it is the person who is being waited for.
                case "CLARIFICATION_REQUESTED" -> {
                    working.remove(record.nodeId());
                    waiting.add(record.nodeId());
                }
                case "CLARIFICATION_ANSWERED" -> {
                    waiting.remove(record.nodeId());
                    working.add(record.nodeId());
                }
                default -> { }
            }
        }
    }

    public static ReliabilityMetrics compute(List<AuditRecord> records) {
        int runsStarted = 0;
        int succeeded = 0;
        int failed = 0;
        int stopped = 0;
        int nodeExecutions = 0;
        int attempts = 0;
        int failedAttempts = 0;
        int retries = 0;
        int rollbacks = 0;
        int fallbacks = 0;
        int granted = 0;
        int rejected = 0;
        int escalated = 0;
        int safeStops = 0;

        Map<String, Instant> runStart = new HashMap<>();
        Map<String, RunClock> runClocks = new HashMap<>();
        List<Duration> endToEnd = new ArrayList<>();
        List<Duration> active = new ArrayList<>();
        Duration totalApprovalWait = Duration.ZERO;
        List<Duration> recoveryTimes = new ArrayList<>();
        Map<String, Integer> gateFailures = new TreeMap<>();
        Map<String, List<Duration>> nodeDurations = new TreeMap<>();
        Map<NodeKey, NodeTrack> tracks = new HashMap<>();

        for (AuditRecord record : records) {
            RunClock clock = runClocks.computeIfAbsent(record.runId(), key -> new RunClock());
            clock.observe(record);
            switch (record.type()) {
                case "RUN_STARTED" -> {
                    runsStarted++;
                    runStart.put(record.runId(), record.timestamp());
                }
                case "RUN_FINISHED" -> {
                    switch (record.data().getOrDefault("status", "")) {
                        case "SUCCEEDED" -> succeeded++;
                        case "FAILED" -> failed++;
                        case "STOPPED" -> stopped++;
                        default -> { }
                    }
                    Instant start = runStart.get(record.runId());
                    if (start != null) {
                        Duration total = Duration.between(start, record.timestamp());
                        endToEnd.add(total);
                        active.add(total.minus(clock.heldUp).isNegative() ? Duration.ZERO : total.minus(clock.heldUp));
                    }
                }
                case "ATTEMPT_STARTED" -> attempts++;
                case "ATTEMPT_FAILED" -> failedAttempts++;
                case "ROLLBACK_PERFORMED" -> rollbacks++;
                case "FALLBACK_USED" -> fallbacks++;
                case "APPROVAL_GRANTED" -> granted++;
                case "APPROVAL_REJECTED" -> rejected++;
                case "APPROVAL_ESCALATED" -> {
                    escalated++;
                    gateFailures.merge(record.data().getOrDefault("gate", "unknown"), 1, Integer::sum);
                }
                case "SAFE_STOP" -> safeStops++;
                case "GATE_FAILED" -> gateFailures.merge(record.data().getOrDefault("gate", "unknown"), 1, Integer::sum);
                case "NODE_TRANSITION" -> {
                    String from = record.data().getOrDefault("from", "");
                    String to = record.data().getOrDefault("to", "");
                    NodeTrack track = tracks.computeIfAbsent(new NodeKey(record.runId(), record.nodeId()),
                            key -> new NodeTrack());
                    Instant at = record.timestamp();

                    if (from.equals("READY") && to.equals("RUNNING")) {
                        nodeExecutions++;
                        track.runningSince = at;
                        track.approvalWaitInEpisode = Duration.ZERO;
                    }
                    if (from.equals("FAILED") && to.equals("RETRYING")) {
                        retries++;
                    }
                    if (to.equals("FAILED") && track.firstFailureAt == null) {
                        track.firstFailureAt = at;
                    }
                    if (to.equals("AWAITING_APPROVAL")) {
                        track.approvalSince = at;
                    } else if (from.equals("AWAITING_APPROVAL") && track.approvalSince != null) {
                        Duration waited = Duration.between(track.approvalSince, at);
                        track.approvalSince = null;
                        track.approvalWaitInEpisode = track.approvalWaitInEpisode.plus(waited);
                        totalApprovalWait = totalApprovalWait.plus(waited);
                    }
                    if (to.equals("SUCCEEDED")) {
                        if (track.firstFailureAt != null) {
                            recoveryTimes.add(Duration.between(track.firstFailureAt, at));
                            track.firstFailureAt = null;
                        }
                        if (track.runningSince != null) {
                            Duration elapsed = Duration.between(track.runningSince, at).minus(track.approvalWaitInEpisode);
                            nodeDurations.computeIfAbsent(record.nodeId(), key -> new ArrayList<>())
                                    .add(elapsed.isNegative() ? Duration.ZERO : elapsed);
                            track.runningSince = null;
                        }
                    }
                    if (to.equals("STALE")) {
                        track.firstFailureAt = null;
                        track.runningSince = null;
                    }
                }
                default -> { }
            }
        }

        int finished = succeeded + failed + stopped;
        Duration mttr = recoveryTimes.isEmpty() ? null : mean(recoveryTimes);
        Map<String, Duration> averageNodeDuration = new LinkedHashMap<>();
        nodeDurations.forEach((node, samples) -> averageNodeDuration.put(node, mean(samples)));

        return new ReliabilityMetrics(
                runsStarted, succeeded, failed, stopped, finished == 0 ? 0.0 : (double) succeeded / finished,
                nodeExecutions, attempts, failedAttempts, retries, ratio(retries, nodeExecutions),
                rollbacks, ratio(rollbacks, nodeExecutions), fallbacks,
                granted, rejected, escalated, safeStops,
                mttr, recoveryTimes.size(),
                LatencyStats.of(endToEnd), LatencyStats.of(active), totalApprovalWait,
                Map.copyOf(gateFailures), averageNodeDuration);
    }

    private static double ratio(int part, int whole) {
        return whole == 0 ? 0.0 : (double) part / whole;
    }

    private static Duration mean(List<Duration> samples) {
        long total = 0;
        for (Duration sample : samples) {
            total += sample.toMillis();
        }
        return Duration.ofMillis(total / samples.size());
    }
}
