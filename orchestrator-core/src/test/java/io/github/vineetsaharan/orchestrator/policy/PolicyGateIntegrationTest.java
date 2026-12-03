package io.github.vineetsaharan.orchestrator.policy;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.EngineConfig;
import io.github.vineetsaharan.orchestrator.engine.NodeAction;
import io.github.vineetsaharan.orchestrator.engine.NodeBinding;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.RetryPolicy;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Workflow;
import io.github.vineetsaharan.orchestrator.engine.WorkflowEngine;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** The policy engine used as a real exit gate inside the workflow engine. */
class PolicyGateIntegrationTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);
    private static final String CODE_PREFIX = "shortener-service/";

    @TempDir
    Path dir;

    private Path auditFile;
    private FileAuditLog audit;
    private InMemoryArtifactStore store;
    private ApprovalBroker broker;
    private PolicyEngine policy;

    @BeforeEach
    void setUp() {
        auditFile = dir.resolve("audit.jsonl");
        audit = new FileAuditLog(auditFile, CLOCK);
        store = new InMemoryArtifactStore(CLOCK);
        broker = new ApprovalBroker(CLOCK);
        policy = PolicyEngine.standard(Set.of(CODE_PREFIX), Set.of("org.springframework"));
    }

    private WorkflowEngine engine(NodeBinding binding) {
        WorkflowGraph graph = WorkflowGraph.builder().node("implement", "implement", false).build();
        return new WorkflowEngine("run-1", new Workflow(graph, List.of(binding)), store, audit, broker,
                new EngineConfig(50, Duration.ofSeconds(20)), CLOCK, duration -> { });
    }

    private NodeBinding guarded(NodeAction action) {
        return NodeBinding.builder("implement", action)
                .retry(RetryPolicy.exponential(3, Duration.ZERO))
                .exitGate(policy.asGate("policy")).build();
    }

    @Test
    void aLeakedSecretStopsTheRunAndNeverReachesTheStoreOrTheAuditLog() throws IOException {
        String secret = "AKIA" + "IOSFODNN7EXAMPLE";

        RunReport report = engine(guarded(context -> List.of(ProducedArtifact.of(
                CODE_PREFIX + "src/Config.java", "String key = \"" + secret + "\";")))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("policy").contains("SEC-001");
        assertThat(store.history(CODE_PREFIX + "src/Config.java")).isEmpty();
        assertThat(Files.readString(auditFile)).doesNotContain(secret);
        assertThat(report.reason()).doesNotContain(secret);
        assertThat(audit.records()).extracting(AuditRecord::type).contains("GATE_FAILED", "SAFE_STOP");
        assertThat(audit.verify().valid()).isTrue();
    }

    @Test
    void aBlockedOutputIsRetriedWithTheViolationAsFeedbackAndThenPasses() {
        AtomicReference<List<String>> feedback = new AtomicReference<>();
        NodeAction agent = context -> {
            if (context.attempt() == 1) {
                return List.of(ProducedArtifact.of(CODE_PREFIX + "src/Dao.java",
                        "String q = \"SELECT * FROM urls WHERE code = '\" + code + \"'\";"));
            }
            feedback.set(context.feedback());
            return List.of(ProducedArtifact.of(CODE_PREFIX + "src/Dao.java",
                    "var ps = conn.prepareStatement(\"SELECT * FROM urls WHERE code = ?\");"));
        };

        RunReport report = engine(guarded(agent)).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(feedback.get()).singleElement().asString()
                .contains("SEC-003").contains("SQL built by string concatenation");
        assertThat(store.latest(CODE_PREFIX + "src/Dao.java").orElseThrow().content()).contains("prepareStatement");
    }

    @Test
    void anOutputTouchingAuthCodeIsEscalatedToAHumanEvenThoughTheNodeIsNotHighImpact() throws Exception {
        String authFile = CODE_PREFIX + "src/main/java/app/auth/LoginService.java";
        WorkflowEngine engine = engine(guarded(context -> List.of(ProducedArtifact.of(authFile, "class LoginService { }"))));

        CompletableFuture<RunReport> future = CompletableFuture.supplyAsync(engine::execute);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (broker.pending().isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }

        assertThat(broker.pending()).singleElement().satisfies(request -> {
            assertThat(request.nodeId()).isEqualTo(NodeId.of("implement"));
            assertThat(request.proposed()).extracting(ProducedArtifact::name).containsExactly(authFile);
        });
        assertThat(store.latest(authFile)).isEmpty();

        broker.approve("run-1", NodeId.of("implement"), "reviewer", "auth change reviewed");
        RunReport report = future.get(20, TimeUnit.SECONDS);

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(store.latest(authFile)).isPresent();
        assertThat(audit.records()).extracting(AuditRecord::type)
                .contains("APPROVAL_ESCALATED", "APPROVAL_REQUESTED", "APPROVAL_GRANTED");
    }

    @Test
    void aCleanChangeFlowsThroughWithoutHumanInvolvement() {
        RunReport report = engine(guarded(context -> List.of(ProducedArtifact.of(
                CODE_PREFIX + "src/main/java/app/url/UrlService.java", "class UrlService { }")))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(broker.pending()).isEmpty();
        assertThat(audit.records()).extracting(AuditRecord::type).doesNotContain("APPROVAL_REQUESTED", "GATE_FAILED");
    }
}
