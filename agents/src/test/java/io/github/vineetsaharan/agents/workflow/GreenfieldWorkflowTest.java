package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.artifact.ArtifactBlocks.Block;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ScriptedModelProvider;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.EngineConfig;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.WorkflowEngine;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.metrics.MetricsCalculator;
import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;
import io.github.vineetsaharan.orchestrator.policy.PolicyEngine;
import org.junit.jupiter.api.AfterEach;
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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.github.vineetsaharan.agents.workflow.SdlcWorkflows.SOURCE_BASE;
import static io.github.vineetsaharan.agents.workflow.SdlcWorkflows.TEST_BASE;
import static io.github.vineetsaharan.orchestrator.run.NodeState.CANCELLED;
import static io.github.vineetsaharan.orchestrator.run.NodeState.FAILED;
import static io.github.vineetsaharan.orchestrator.run.NodeState.ROLLED_BACK;
import static io.github.vineetsaharan.orchestrator.run.NodeState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;

/** The full greenfield workflow with scripted agents: the same engine, gates and approvals as a real run. */
class GreenfieldWorkflowTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);
    private static final String RUN = "run-greenfield";

    @TempDir
    Path dir;

    private Path auditFile;
    private FileAuditLog audit;
    private InMemoryArtifactStore store;
    private ApprovalBroker broker;
    private Workspace workspace;
    private ScriptedModelProvider provider;
    private Reviewer reviewer;
    private BuildRunner buildRunner;
    private final List<List<String>> filesSeenByBuild = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        auditFile = dir.resolve("audit.jsonl");
        audit = new FileAuditLog(auditFile, CLOCK);
        store = new InMemoryArtifactStore(CLOCK);
        broker = new ApprovalBroker(CLOCK);
        workspace = new Workspace(dir.resolve("workspace"), dir.resolve("snapshots"));
        provider = happyPathScripts();
        reviewer = new Reviewer(broker);
        buildRunner = path -> {
            filesSeenByBuild.add(workspace.files());
            return new BuildResult(true, 0, "BUILD SUCCESS\nTests run: 12, Failures: 0", Duration.ofSeconds(3));
        };
        SdlcWorkflows.seedInputs(store, "Build a URL shortener with custom aliases and expiry.", "openapi: 3.0.3");
    }

    @AfterEach
    void tearDown() {
        reviewer.stop();
    }

    // ------------------------------------------------------------ scripts and harness

    private static String blocks(Block... blocks) {
        return ArtifactBlocks.format(blocks);
    }

    private static ScriptedModelProvider happyPathScripts() {
        return new ScriptedModelProvider()
                .onText("requirements-analyst", blocks(new Block("requirements-spec", "# Requirements\n1. Shorten a URL.")))
                .onText("architect", blocks(new Block("design-doc", "# Design\nPackages: url, analytics, auth.")))
                .onText("implementer-core", blocks(new Block(SOURCE_BASE + "url/UrlService.java",
                        "package io.github.vineetsaharan.shortener.url;\npublic class UrlService { }")))
                .onText("implementer-analytics", blocks(new Block(SOURCE_BASE + "analytics/ClickRecorder.java",
                        "package io.github.vineetsaharan.shortener.analytics;\npublic class ClickRecorder { }")))
                .onText("implementer-auth", blocks(new Block(SOURCE_BASE + "auth/AuthService.java",
                        "package io.github.vineetsaharan.shortener.auth;\npublic class AuthService { }")))
                .onText("test-engineer", blocks(
                        new Block("docs/test-plan.md", "# Test plan\nUnit, integration, contract."),
                        new Block(TEST_BASE + "java/io/github/vineetsaharan/shortener/url/UrlServiceTest.java",
                                "class UrlServiceTest { }")))
                .onText("doc-writer", blocks(
                        new Block("docs/architecture.md", "# Architecture"),
                        new Block("docs/runbook.md", "# Runbook")))
                .onText("release-manager", blocks(new Block("docs/release-readiness.md",
                        "Ready with conditions. Evidence: build report.")));
    }

    private WorkflowEngine engine() {
        SdlcWorkflows.Resources resources = new SdlcWorkflows.Resources(provider, workspace, buildRunner,
                PolicyEngine.standard(SdlcWorkflows.ALLOWED_PATH_PREFIXES, SdlcWorkflows.ALLOWED_DEPENDENCY_GROUPS),
                Duration.ZERO);
        return new WorkflowEngine(RUN, SdlcWorkflows.greenfield(resources), store, audit, broker,
                new EngineConfig(100, Duration.ofSeconds(30)), CLOCK, duration -> { });
    }

    private RunReport run() {
        reviewer.start();
        return engine().execute();
    }

    private List<String> auditTypes() {
        return audit.records().stream().map(AuditRecord::type).toList();
    }

    /**
     * Test stand-in for the human reviewer: approves every request, except that listed nodes are rejected once
     * with a comment first. Production code never approves anything itself.
     */
    private static final class Reviewer {
        private final ApprovalBroker broker;
        private final Map<String, String> rejectOnce = new ConcurrentHashMap<>();
        private final List<String> approvedNodes = new CopyOnWriteArrayList<>();
        private volatile boolean running;
        private Thread thread;

        Reviewer(ApprovalBroker broker) {
            this.broker = broker;
        }

        void rejectOnce(String node, String comment) {
            rejectOnce.put(node, comment);
        }

        void start() {
            running = true;
            thread = Thread.ofVirtual().start(() -> {
                while (running) {
                    for (ApprovalRequest request : broker.pending(RUN)) {
                        String node = request.nodeId().value();
                        try {
                            String comment = rejectOnce.remove(node);
                            if (comment != null) {
                                broker.reject(RUN, request.nodeId(), "reviewer", comment);
                            } else {
                                approvedNodes.add(node);
                                broker.approve(RUN, request.nodeId(), "reviewer", "ok");
                            }
                        } catch (IllegalStateException alreadyHandled) {
                            // request withdrawn by a safe-stop between listing and deciding
                        }
                    }
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
        }

        void stop() {
            running = false;
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    // ------------------------------------------------------------ the scenarios

    @Test
    void fullGreenfieldRunSucceedsWithApprovalsOnlyWhereRequired() {
        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).hasSize(10);
        assertThat(report.nodeStates().values()).containsOnly(SUCCEEDED);
        assertThat(reviewer.approvedNodes).containsExactlyInAnyOrder("design", "impl-auth", "release-readiness");
    }

    @Test
    void generatedFilesAreMaterialisedAndTheBuildSawThemAllBeforeRunning() {
        run();

        assertThat(workspace.files()).containsExactlyInAnyOrder(
                SOURCE_BASE + "url/UrlService.java",
                SOURCE_BASE + "analytics/ClickRecorder.java",
                SOURCE_BASE + "auth/AuthService.java",
                TEST_BASE + "java/io/github/vineetsaharan/shortener/url/UrlServiceTest.java",
                "docs/test-plan.md");
        assertThat(filesSeenByBuild).hasSize(1);
        assertThat(filesSeenByBuild.get(0)).hasSize(5);
        assertThat(store.latest(SdlcWorkflows.MANIFEST).orElseThrow().content())
                .contains("UrlService.java").contains("AuthService.java").contains("sha256:");
    }

    @Test
    void everyStageIsTraceableBackToTheOriginalRequirement() {
        run();

        List<String> lineage = store.lineage(store.latest("docs/release-readiness.md").orElseThrow().ref())
                .stream().map(ArtifactVersion::name).toList();

        assertThat(lineage).contains(SdlcWorkflows.BUILD_REPORT, SdlcWorkflows.MANIFEST, "design-doc",
                "requirements-spec", SdlcWorkflows.BRIEF, SdlcWorkflows.API_CONTRACT,
                SOURCE_BASE + "url/UrlService.java");
        assertThat(store.dependentsOf(new ArtifactRef(SdlcWorkflows.BRIEF, 1))).extracting(ArtifactVersion::name)
                .contains("requirements-spec", "design-doc", "docs/release-readiness.md");
    }

    @Test
    void auditTrailIsIntactAndMetricsReflectTheApprovalsAndCleanRun() {
        RunReport report = run();

        ReliabilityMetrics metrics = MetricsCalculator.compute(audit.records());

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(audit.verify().valid()).isTrue();
        assertThat(metrics.successRate()).isEqualTo(1.0);
        assertThat(metrics.nodeExecutions()).isEqualTo(10);
        assertThat(metrics.retries()).isZero();
        assertThat(metrics.rollbacks()).isZero();
        assertThat(metrics.approvalsGranted()).isEqualTo(3);
        assertThat(metrics.approvalsRejected()).isZero();
        assertThat(metrics.approvalsEscalated()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void rejectedDesignIsRevisedUsingTheReviewersCommentAndTheOldVersionNeverEntersTheStore() {
        provider.on("architect", request -> io.github.vineetsaharan.agents.model.ModelResponse.of(blocks(
                new Block("design-doc", request.feedback().isEmpty()
                        ? "# Design v1"
                        : "# Design v2 addressing: " + request.feedback().get(0)))));
        reviewer.rejectOnce("design", "add rate limiting");

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        List<ModelRequest> architectCalls = provider.requestsFor("architect");
        assertThat(architectCalls).hasSize(2);
        assertThat(architectCalls.get(1).feedback()).singleElement().asString().contains("add rate limiting");
        assertThat(store.history("design-doc")).hasSize(1);
        assertThat(store.latest("design-doc").orElseThrow().content()).contains("v2").contains("add rate limiting");
        assertThat(auditTypes()).contains("APPROVAL_REJECTED");
    }

    @Test
    void guardrailBlocksUnsafeCodeAndTheAgentFixesItOnTheNextAttempt() {
        provider.onAttempts("implementer-core",
                blocks(new Block(SOURCE_BASE + "url/UrlRepository.java",
                        "String q = \"SELECT * FROM urls WHERE code = '\" + code + \"'\";")),
                blocks(new Block(SOURCE_BASE + "url/UrlRepository.java",
                        "var ps = conn.prepareStatement(\"SELECT * FROM urls WHERE code = ?\");")));

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(provider.requestsFor("implementer-core")).hasSize(2);
        assertThat(provider.requestsFor("implementer-core").get(1).feedback()).singleElement().asString()
                .contains("SEC-003").contains("SQL built by string concatenation");
        assertThat(workspace.read(SOURCE_BASE + "url/UrlRepository.java").orElseThrow()).contains("prepareStatement");
        assertThat(MetricsCalculator.compute(audit.records()).retries()).isEqualTo(1);
    }

    @Test
    void anAgentWritingOutsideItsGrantFailsTheRunWithNothingMaterialised() {
        provider.onText("implementer-analytics", blocks(new Block(SOURCE_BASE + "url/Sneaky.java", "class Sneaky { }")));

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("node impl-analytics failed").contains("may not write");
        assertThat(report.nodeStates()).containsEntry(NodeId.of("impl-analytics"), FAILED)
                .containsEntry(NodeId.of("assemble"), CANCELLED)
                .containsEntry(NodeId.of("release-readiness"), CANCELLED);
        assertThat(workspace.files()).isEmpty();
        assertThat(provider.requestsFor("implementer-analytics")).hasSize(3);
    }

    @Test
    void aLeakedSecretSafeStopsTheRunBeforeAnythingIsStoredOrWritten() throws IOException {
        String secret = "gh" + "p_" + "a".repeat(36);
        provider.onText("implementer-analytics", blocks(new Block(SOURCE_BASE + "analytics/Config.java",
                "String token = \"" + secret + "\";")));

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("SEC-001");
        assertThat(workspace.files()).isEmpty();
        assertThat(store.latest(SOURCE_BASE + "analytics/Config.java")).isEmpty();
        assertThat(Files.readString(auditFile)).doesNotContain(secret);
        assertThat(report.reason()).doesNotContain(secret);
        assertThat(audit.verify().valid()).isTrue();
    }

    @Test
    void aFailingBuildRollsTheWorkspaceBackAndHaltsBeforeRelease() {
        buildRunner = path -> new BuildResult(false, 1, "[ERROR] COMPILATION ERROR in UrlService", Duration.ofSeconds(2));

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("node build-and-test failed").contains("COMPILATION ERROR");
        assertThat(report.nodeStates()).containsEntry(NodeId.of("build-and-test"), ROLLED_BACK)
                .containsEntry(NodeId.of("release-readiness"), CANCELLED)
                .containsEntry(NodeId.of("assemble"), SUCCEEDED);
        assertThat(workspace.files()).isEmpty();
        assertThat(store.latest(SdlcWorkflows.BUILD_REPORT)).isEmpty();
        assertThat(auditTypes()).contains("ROLLBACK_PERFORMED", "RUN_HALTED");
        assertThat(MetricsCalculator.compute(audit.records()).rollbacks()).isEqualTo(1);
    }

    @Test
    void releaseIsBlockedWhenRequiredEvidenceIsMissing() {
        provider.onText("test-engineer", blocks(new Block(TEST_BASE + "java/io/github/vineetsaharan/shortener/url/UrlServiceTest.java",
                "class UrlServiceTest { }")));

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("node release-readiness failed").contains("release-evidence")
                .contains("required artifact 'docs/test-plan.md' is missing");
        assertThat(report.nodeStates()).containsEntry(NodeId.of("release-readiness"), FAILED)
                .containsEntry(NodeId.of("build-and-test"), SUCCEEDED);
        assertThat(store.latest("docs/release-readiness.md")).isEmpty();
        assertThat(reviewer.approvedNodes).doesNotContain("release-readiness");
    }

    @Test
    void theGraphHasTheDocumentedShape() {
        var graph = SdlcWorkflows.greenfieldGraph();

        assertThat(graph.roots()).containsExactly(NodeId.of("requirements"));
        assertThat(graph.dependentsOf(NodeId.of("design"))).containsExactlyInAnyOrder(
                NodeId.of("impl-core"), NodeId.of("impl-analytics"), NodeId.of("impl-auth"),
                NodeId.of("test-design"), NodeId.of("docs"));
        assertThat(graph.dependenciesOf(NodeId.of("assemble"))).containsExactlyInAnyOrder(
                NodeId.of("impl-core"), NodeId.of("impl-analytics"), NodeId.of("impl-auth"), NodeId.of("test-design"));
        assertThat(graph.dependenciesOf(NodeId.of("release-readiness"))).containsExactlyInAnyOrder(
                NodeId.of("build-and-test"), NodeId.of("docs"));
        assertThat(Set.of("design", "impl-auth", "release-readiness")).allSatisfy(
                id -> assertThat(graph.node(NodeId.of(id)).highImpact()).isTrue());
    }
}
