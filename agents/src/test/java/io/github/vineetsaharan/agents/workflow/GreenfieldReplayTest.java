package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.artifact.ArtifactBlocks.Block;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ScriptedModelProvider;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.agents.workspace.WorkspaceScaffold;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.EngineConfig;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.WorkflowEngine;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.metrics.MetricsCalculator;
import io.github.vineetsaharan.orchestrator.policy.PolicyEngine;
import io.github.vineetsaharan.orchestrator.policy.PolicyReport;
import io.github.vineetsaharan.orchestrator.policy.Severity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static io.github.vineetsaharan.orchestrator.run.NodeState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;

/** The replay must be the real baseline, governed by the real workflow, with nothing copied or left out. */
class GreenfieldReplayTest {

    private static final String RUN = "run-replay";

    @TempDir
    Path dir;

    private final Path repo = RepositoryLocator.root();
    /** The frozen v1 product. Greenfield must reproduce exactly this, however the live code evolves later. */
    private final Path baseline = repo.resolve("scenarios/baseline");
    private Workspace workspace;
    private InMemoryArtifactStore store;
    private FileAuditLog audit;
    private ApprovalBroker broker;
    private Thread reviewer;
    private volatile boolean reviewing;
    private final List<String> approvedNodes = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        workspace = new Workspace(dir.resolve("workspace"), dir.resolve("snapshots"));
        store = new InMemoryArtifactStore(Clock.systemUTC());
        audit = new FileAuditLog(dir.resolve("audit.jsonl"), Clock.systemUTC());
        broker = new ApprovalBroker(Clock.systemUTC());
    }

    @AfterEach
    void tearDown() {
        reviewing = false;
        if (reviewer != null) {
            reviewer.interrupt();
        }
    }

    private static String lf(String text) {
        return text.replace("\r\n", "\n");
    }

    private Set<String> allSourceFiles() throws IOException {
        Path module = baseline.resolve("shortener-service");
        try (Stream<Path> walk = Files.walk(module)) {
            Set<String> names = new TreeSet<>();
            walk.filter(Files::isRegularFile).forEach(file -> {
                Path relative = module.relativize(file);
                String first = relative.getName(0).toString();
                if (relative.getNameCount() > 1 && (first.equals("target") || first.equals("data") || first.equals("logs"))) {
                    return;
                }
                names.add("shortener-service/" + relative.toString().replace('\\', '/'));
            });
            return names;
        }
    }

    private RunReport replay(BuildRunner buildRunner) throws IOException {
        WorkspaceScaffold.install(workspace, repo);
        SdlcWorkflows.seedInputs(store, GreenfieldReplay.requirementBrief(),
                Files.readString(baseline.resolve("specs/shortener-api.yaml"), StandardCharsets.UTF_8));
        SdlcWorkflows.Resources resources = SdlcWorkflows.Resources.standard(
                GreenfieldReplay.provider(baseline), workspace, buildRunner);
        WorkflowEngine engine = new WorkflowEngine(RUN, SdlcWorkflows.greenfield(
                new SdlcWorkflows.Resources(resources.provider(), workspace, buildRunner, resources.policy(), Duration.ZERO)),
                store, audit, broker, new EngineConfig(100, Duration.ofSeconds(60)), Clock.systemUTC(), duration -> { });
        reviewing = true;
        reviewer = Thread.ofVirtual().start(() -> {
            while (reviewing) {
                for (ApprovalRequest request : broker.pending(RUN)) {
                    try {
                        approvedNodes.add(request.nodeId().value());
                        broker.approve(RUN, request.nodeId(), "test-reviewer", "ok");
                    } catch (IllegalStateException alreadyDecided) {
                        // withdrawn between listing and deciding
                    }
                }
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        return engine.execute();
    }

    private static BuildRunner passingBuild() {
        return path -> new BuildResult(true, 0,
                "[INFO] Tests run: 134, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS", Duration.ofSeconds(1));
    }

    // ------------------------------------------------------------ the source tree

    @Test
    void everyShortenerFileIsOwnedByExactlyOneAgentAndNothingIsLeftOut() throws IOException {
        Map<String, List<Block>> byRole = GreenfieldReplay.sourceFilesByRole(baseline);

        List<String> assigned = byRole.values().stream().flatMap(List::stream).map(Block::name).toList();

        assertThat(assigned).doesNotHaveDuplicates();
        assertThat(new TreeSet<>(assigned)).isEqualTo(allSourceFiles());
        assertThat(byRole.get("implementer-core")).extracting(Block::name)
                .contains("shortener-service/pom.xml",
                        SdlcWorkflows.SOURCE_BASE + "ShortenerApplication.java",
                        SdlcWorkflows.SOURCE_BASE + "url/UrlService.java",
                        "shortener-service/src/main/resources/db/migration/V1__initial_schema.sql");
        assertThat(byRole.get("implementer-analytics")).extracting(Block::name)
                .contains(SdlcWorkflows.SOURCE_BASE + "analytics/ClickRecorder.java");
        assertThat(byRole.get("implementer-auth")).extracting(Block::name)
                .contains(SdlcWorkflows.SOURCE_BASE + "auth/SecurityConfig.java");
        assertThat(byRole.get("test-engineer")).extracting(Block::name)
                .contains(SdlcWorkflows.TEST_BASE + "resources/application-test.yml");
    }

    @Test
    void theStandardPolicyAcceptsTheRealCodeAndOnlyEscalatesTheSensitiveParts() {
        PolicyEngine policy = PolicyEngine.standard(SdlcWorkflows.ALLOWED_PATH_PREFIXES, SdlcWorkflows.ALLOWED_DEPENDENCY_GROUPS);

        GreenfieldReplay.sourceFilesByRole(baseline).forEach((role, blocks) -> {
            List<ProducedArtifact> outputs = blocks.stream().map(b -> ProducedArtifact.of(b.name(), b.content())).toList();
            PolicyReport report = policy.evaluate(new GateContext(RUN, NodeId.of("x"), store, outputs));

            assertThat(report.violations().stream().filter(v -> v.severity() != Severity.ESCALATE))
                    .as("blocking findings for %s", role).isEmpty();
        });
    }

    // ------------------------------------------------------------ the full replay

    @Test
    void theGovernedRunReproducesTheBaselineByteForByte() throws IOException {
        RunReport report = replay(passingBuild());

        assertThat(report.status()).as(report.reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).hasSize(10);
        assertThat(report.nodeStates().values()).containsOnly(SUCCEEDED);

        for (String name : allSourceFiles()) {
            String expected = lf(Files.readString(baseline.resolve(name), StandardCharsets.UTF_8));
            assertThat(workspace.read(name)).as(name).contains(expected);
        }
        assertThat(workspace.files()).contains("pom.xml", "mvnw", "mvnw.cmd", ".mvn/wrapper/maven-wrapper.properties");
        // Source files, the four scaffold files, and the test plan. Documents written after assembly stay in the store.
        assertThat(workspace.files()).hasSize(allSourceFiles().size() + 4 + 1).contains("docs/test-plan.md");
        assertThat(audit.verify().valid()).isTrue();
    }

    @Test
    void humanApprovalWasRequiredForDesignSchemaAuthTheirTestsAndRelease() throws IOException {
        replay(passingBuild());

        // impl-core is escalated by the policy (schema migration, build file); test-design because its tests sit in
        // the auth package, which the path-based change-control rule treats as sensitive. The rest need no human.
        assertThat(approvedNodes).containsExactlyInAnyOrder(
                "design", "impl-core", "impl-auth", "test-design", "release-readiness");
        assertThat(MetricsCalculator.compute(audit.records()).approvalsEscalated()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void theArchitectureDocumentDescribesTheAssembledPackagesAndTheRunbookTheRealConfiguration() throws IOException {
        replay(passingBuild());

        String architecture = store.latest("docs/architecture.md").orElseThrow().content();
        String runbook = store.latest("docs/runbook.md").orElseThrow().content();

        assertThat(architecture).contains("**url**").contains("**analytics**").contains("**auth**").contains("**common**")
                .contains("UrlService.java").contains("ClickRecorder.java").contains("SecurityConfig.java");
        assertThat(runbook).contains("SHORTENER_JWT_SECRET").contains("shortener_clicks_dropped_total").contains("8081");
    }

    @Test
    void releaseReadinessQuotesTheBuildEvidenceItWasGiven() throws IOException {
        replay(passingBuild());

        String release = store.latest("docs/release-readiness.md").orElseThrow().content();

        assertThat(release).contains("Ready with conditions").contains("Tests run: 134, Failures: 0, Errors: 0, Skipped: 0")
                .contains("PostgreSQL itself has not been exercised");
    }

    @Test
    void theReleaseAssessmentRefusesToClaimReadinessWithoutEvidence() throws Exception {
        ScriptedModelProvider provider = GreenfieldReplay.provider(baseline);

        String noTests = provider.complete(request("[INFO] BUILD SUCCESS")).content();
        String failing = provider.complete(request("result: FAILURE\n[INFO] Tests run: 5, Failures: 2, Errors: 0, Skipped: 0")).content();
        String skipped = provider.complete(request("BUILD SKIPPED (operator flag)")).content();

        for (String answer : List.of(noTests, failing, skipped)) {
            assertThat(answer).contains("NOT READY").doesNotContain("Ready with conditions");
        }
    }

    private static ModelRequest request(String buildReport) {
        return new ModelRequest("release-manager", "", "task", Map.of(SdlcWorkflows.BUILD_REPORT, buildReport),
                List.of(), 1, false);
    }

    // ------------------------------------------------------------ the scaffold

    @Test
    void theScaffoldPomKeepsTheParentConfigurationButBuildsOnlyTheGeneratedModule() throws IOException {
        WorkspaceScaffold.install(workspace, repo);

        String pom = workspace.read("pom.xml").orElseThrow();

        assertThat(pom).contains("<module>shortener-service</module>")
                .doesNotContain("<module>orchestrator-core</module>").doesNotContain("<module>agents</module>")
                .contains("<maven.compiler.parameters>true</maven.compiler.parameters>");
        assertThat(workspace.read(".mvn/wrapper/maven-wrapper.properties")).isPresent();
        assertThat(workspace.read("mvnw.cmd")).isPresent();
    }

    @Test
    void aRollbackLeavesTheScaffoldInPlaceSoTheWorkspaceCanStillBuild() throws IOException {
        BuildRunner failing = path -> new BuildResult(false, 1, "[ERROR] COMPILATION ERROR", Duration.ofSeconds(1));

        RunReport report = replay(failing);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(workspace.files()).containsExactlyInAnyOrder("pom.xml", "mvnw", "mvnw.cmd", ".mvn/wrapper/maven-wrapper.properties");
    }

    @Test
    void artifactBlocksRoundTripTheRealSourceExactly() {
        List<Block> blocks = GreenfieldReplay.sourceFilesByRole(baseline).get("implementer-core");

        assertThat(ArtifactBlocks.parse(ArtifactBlocks.format(blocks))).isEqualTo(blocks);
        assertThat(new ArrayList<>(blocks)).isNotEmpty();
    }
}
