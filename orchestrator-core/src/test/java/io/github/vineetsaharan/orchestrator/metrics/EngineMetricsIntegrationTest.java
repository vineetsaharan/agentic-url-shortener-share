package io.github.vineetsaharan.orchestrator.metrics;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.EngineConfig;
import io.github.vineetsaharan.orchestrator.engine.NodeBinding;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.RetryPolicy;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Workflow;
import io.github.vineetsaharan.orchestrator.engine.WorkflowEngine;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Metrics computed from the audit log of a real engine run, not from hand-built records. */
class EngineMetricsIntegrationTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    @Test
    void auditLogOfARealRunYieldsConsistentMetrics() {
        FileAuditLog audit = new FileAuditLog(dir.resolve("audit.jsonl"), CLOCK);
        AtomicInteger flakyCalls = new AtomicInteger();
        WorkflowGraph graph = WorkflowGraph.builder()
                .node("design", "design", false)
                .node("build", "build", false, "design")
                .node("docs", "docs", false, "design")
                .node("release", "release", false, "build", "docs")
                .build();
        Workflow workflow = new Workflow(graph, List.of(
                NodeBinding.builder("design", context -> List.of(ProducedArtifact.of("design-doc", "d"))).build(),
                NodeBinding.builder("build", context -> {
                    if (flakyCalls.incrementAndGet() < 3) {
                        throw new IllegalStateException("flaky");
                    }
                    return List.of(ProducedArtifact.of("code", "c"));
                }).retry(RetryPolicy.exponential(3, Duration.ZERO)).build(),
                NodeBinding.builder("docs", context -> List.of(ProducedArtifact.of("docs", "x"))).build(),
                NodeBinding.builder("release", context -> List.of(ProducedArtifact.of("release", "r"))).build()));

        RunReport report = new WorkflowEngine("run-1", workflow, new InMemoryArtifactStore(CLOCK), audit,
                new ApprovalBroker(CLOCK), EngineConfig.defaults(), CLOCK, duration -> { }).execute();
        ReliabilityMetrics metrics = MetricsCalculator.compute(audit.records());

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(metrics.runsStarted()).isEqualTo(1);
        assertThat(metrics.successRate()).isEqualTo(1.0);
        assertThat(metrics.nodeExecutions()).isEqualTo(4);
        assertThat(metrics.attempts()).isEqualTo(6);
        assertThat(metrics.failedAttempts()).isEqualTo(2);
        assertThat(metrics.retries()).isEqualTo(2);
        assertThat(metrics.retryRate()).isEqualTo(0.5);
        assertThat(metrics.rollbacks()).isZero();
        assertThat(metrics.recoveries()).isEqualTo(1);
        assertThat(metrics.averageNodeDuration()).containsOnlyKeys("design", "build", "docs", "release");
        assertThat(audit.verify().valid()).isTrue();
    }
}
