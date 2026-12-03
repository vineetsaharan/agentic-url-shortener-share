package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.artifact.ArtifactBlocks.Block;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ScriptedModelProvider;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static io.github.vineetsaharan.orchestrator.run.NodeState.CANCELLED;
import static io.github.vineetsaharan.orchestrator.run.NodeState.FAILED;
import static io.github.vineetsaharan.orchestrator.run.NodeState.ROLLED_BACK;
import static io.github.vineetsaharan.orchestrator.run.NodeState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;

/** The brownfield scenario: v1 becomes v2 through the governed workflow, with the real code and the real analysis. */
class BrownfieldWorkflowTest {

    private static final String SRC = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/";

    @TempDir
    Path temp;

    private ScenarioHarness h;
    private ScriptedModelProvider replay;

    @BeforeEach
    void setUp() throws IOException {
        h = new ScenarioHarness(temp);
        replay = BrownfieldReplay.provider(h.baselineRoot, h.repo);
        BrownfieldWorkflows.seedInputs(h.store, BrownfieldReplay.changeRequest(), h.baselineContract(), h.baselineManifest());
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private RunReport run() {
        return h.run(BrownfieldWorkflows.standalone(h.resources(replay, h.fakeBuild())));
    }

    private static String lf(String text) {
        return text.replace("\r\n", "\n");
    }

    private Set<String> files(Path root, String top) throws IOException {
        Path base = root.resolve(top);
        try (Stream<Path> walk = Files.walk(base)) {
            Set<String> names = new TreeSet<>();
            walk.filter(Files::isRegularFile).forEach(f -> {
                Path relative = root.relativize(f);
                String first = relative.getNameCount() > 1 ? relative.getName(1).toString() : "";
                if (!first.equals("target") && !first.equals("data") && !first.equals("logs")) {
                    names.add(relative.toString().replace('\\', '/'));
                }
            });
            return names;
        }
    }

    // ------------------------------------------------------------ the whole scenario

    @Test
    void theGovernedChangeTurnsTheExistingSystemIntoTheLiveOneByteForByte() throws IOException {
        RunReport report = run();

        assertThat(report.status()).as(report.reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).hasSize(12);
        assertThat(report.nodeStates().values()).containsOnly(SUCCEEDED);

        for (String top : List.of("shortener-service", "specs")) {
            for (String name : files(h.repo, top)) {
                assertThat(h.workspace.read(name)).as(name).isPresent();
                assertThat(lf(h.workspace.read(name).orElseThrow())).as(name)
                        .isEqualTo(lf(Files.readString(h.repo.resolve(name), StandardCharsets.UTF_8)));
            }
        }
        assertThat(h.audit.verify().valid()).isTrue();
    }

    @Test
    void theChangeIsMinimalAndConfinedToTheSignInFeature() throws IOException {
        run();

        String manifest = h.text(BrownfieldWorkflows.CHANGE_MANIFEST);
        List<String> changedFiles = manifest.lines().filter(l -> l.startsWith("| ") && (l.contains("ADDED") || l.contains("MODIFIED")))
                .map(l -> l.split("\\|")[1].strip()).toList();

        assertThat(changedFiles).isNotEmpty();
        assertThat(changedFiles).noneMatch(name -> name.contains("/url/") || name.contains("/analytics/"));
        assertThat(changedFiles).noneMatch(name -> name.endsWith("pom.xml"));
        assertThat(changedFiles).contains(SRC + "auth/RiskEngine.java", SRC + "auth/AuthService.java",
                "shortener-service/src/main/resources/db/migration/V2__risk_based_login.sql", "specs/shortener-api.yaml");
        assertThat(manifest).contains("Untouched baseline files:").contains("MODIFIED").contains("ADDED");
        long untouched = Long.parseLong(manifest.lines().filter(l -> l.startsWith("Untouched baseline files: "))
                .findFirst().orElseThrow().split(" ")[3]);
        assertThat(untouched).as("most of the existing system is left alone").isGreaterThan(30);
    }

    @Test
    void impactAnalysisRanOnTheRealCodeAndSetTheBoundaryTheChangeThenStayedInside() {
        run();

        String impact = h.text(BrownfieldWorkflows.IMPACT_REPORT);

        assertThat(impact).contains("AuthController", "AuthService").contains("/auth/login").contains("users")
                .contains("UrlController uses CurrentUser").contains("UrlApiTest");
        assertThat(h.auditOf("GATE_FAILED")).as("no step strayed outside the predicted scope").isEmpty();
    }

    @Test
    void humansApprovedTheDesignTheContractTheSchemaTheAuthCodeItsTestsAndTheRelease() {
        run();

        assertThat(h.approvedNodes).containsExactlyInAnyOrder(
                "change-design", "contract-update", "impl-schema", "impl-auth-risk", "test-update", "release-readiness");
        assertThat(h.auditOf("APPROVAL_ESCALATED")).extracting(r -> r.nodeId()).contains("contract-update", "impl-schema", "test-update");
    }

    @Test
    void theContractWasChangedBeforeTheCodeAndTheCodeCitesTheUpdatedContract() {
        run();

        List<AuditRecord> records = h.audit.records();
        int contractDone = indexOfTransition(records, "contract-update", "SUCCEEDED");
        int codeStarted = indexOfTransition(records, "impl-auth-risk", "RUNNING");
        assertThat(contractDone).isPositive().isLessThan(codeStarted);

        ArtifactVersion risk = h.store.latest(SRC + "auth/RiskEngine.java").orElseThrow();
        assertThat(risk.inputs()).extracting(ref -> ref.name())
                .contains(BrownfieldWorkflows.UPDATED_CONTRACT, BrownfieldWorkflows.CHANGE_DESIGN, BrownfieldWorkflows.IMPACT_REPORT);
    }

    @Test
    void independentWorkRanInParallelAndTheBaselineWasProvenBeforeAnythingWasChanged() {
        run();

        List<AuditRecord> records = h.audit.records();
        int baselineDone = indexOfTransition(records, "baseline-check", "SUCCEEDED");
        int applyStarted = indexOfTransition(records, "apply-changes", "RUNNING");
        assertThat(baselineDone).isLessThan(applyStarted);
        assertThat(h.text(RegressionGate.BASELINE_REPORT)).contains("Tests run: 134, Failures: 0");
        assertThat(h.text(SdlcWorkflows.BUILD_REPORT)).contains("Tests run: 165, Failures: 0");
    }

    private static int indexOfTransition(List<AuditRecord> records, String node, String to) {
        for (int i = 0; i < records.size(); i++) {
            AuditRecord r = records.get(i);
            if (r.type().equals("NODE_TRANSITION") && node.equals(r.nodeId()) && to.equals(r.data().get("to"))) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void everyChangedFileTracesBackToTheOriginalRequestAndTheBaselineItStartedFrom() {
        run();

        List<String> lineage = h.store.lineage(h.store.latest("docs/change-release-readiness.md").orElseThrow().ref())
                .stream().map(ArtifactVersion::name).toList();

        assertThat(lineage).contains(BrownfieldWorkflows.CHANGE_REQUEST, BrownfieldWorkflows.BASELINE_MANIFEST,
                BrownfieldWorkflows.CHANGE_DESIGN, BrownfieldWorkflows.IMPACT_REPORT, BrownfieldWorkflows.CHANGE_SPEC,
                SRC + "auth/RiskEngine.java", BrownfieldWorkflows.UPDATED_CONTRACT);
    }

    @Test
    void theChangeSummaryAndReleaseAssessmentQuoteTheEvidence() {
        run();

        String summary = h.text("docs/change-summary.md");
        String release = h.text("docs/change-release-readiness.md");

        assertThat(summary).contains("Added (").contains("Modified (").contains(SRC + "auth/RiskEngine.java")
                .contains("Packages with no dependency on this change: ").contains("shortener_auth_risk_decisions_total");
        assertThat(release).contains("Ready with conditions").contains("Tests run: 134, Failures: 0, Errors: 0, Skipped: 0")
                .contains("Tests run: 165, Failures: 0, Errors: 0, Skipped: 0").contains("Tests added: 31")
                .contains("A real `ChallengeSender`");
    }

    @Test
    void metricsShowACleanRunWithTheExpectedHumanCheckpoints() {
        run();

        var metrics = MetricsCalculator.compute(h.audit.records());

        assertThat(metrics.successRate()).isEqualTo(1.0);
        assertThat(metrics.nodeExecutions()).isEqualTo(12);
        assertThat(metrics.approvalsGranted()).isEqualTo(6);
        assertThat(metrics.rollbacks()).isZero();
    }

    // ------------------------------------------------------------ the replay itself

    @Test
    void everyDifferingFileBelongsToExactlyOneChangeAgentAndNoFeatureOutsideSignInIsTouched() {
        Map<String, List<Block>> byRole = BrownfieldReplay.changesByRole(h.baselineRoot, h.repo);

        List<String> all = byRole.values().stream().flatMap(List::stream).map(Block::name).toList();

        assertThat(all).doesNotHaveDuplicates();
        assertThat(byRole.get("contract-editor")).extracting(Block::name).containsExactly("specs/shortener-api.yaml");
        assertThat(byRole.get("implementer-schema")).extracting(Block::name)
                .containsExactly("shortener-service/src/main/resources/db/migration/V2__risk_based_login.sql");
        assertThat(byRole.get("implementer-risk")).extracting(Block::name).contains(SRC + "auth/RiskEngine.java",
                SRC + "common/ShortenerProperties.java", "shortener-service/src/main/resources/application.yml");
        assertThat(byRole.get("test-engineer-change")).extracting(Block::name)
                .contains("shortener-service/src/test/java/io/github/vineetsaharan/shortener/auth/RiskBasedLoginApiTest.java",
                        "shortener-service/src/test/resources/application-test.yml");
        assertThat(all).noneMatch(name -> name.contains("/url/") || name.contains("/analytics/"));
    }

    @Test
    void theStandardPolicyAcceptsTheRealChangeAndOnlyEscalatesTheSensitiveParts() {
        PolicyEngine policy = PolicyEngine.standard(BrownfieldWorkflows.PATH_PREFIXES, SdlcWorkflows.ALLOWED_DEPENDENCY_GROUPS);

        BrownfieldReplay.changesByRole(h.baselineRoot, h.repo).forEach((role, blocks) -> {
            List<ProducedArtifact> outputs = blocks.stream().map(b -> ProducedArtifact.of(b.name(), b.content())).toList();
            PolicyReport report = policy.evaluate(new GateContext("run", NodeId.of("x"), h.store, outputs));

            assertThat(report.violations().stream().filter(v -> v.severity() != Severity.ESCALATE))
                    .as("blocking findings for %s", role).isEmpty();
        });
    }

    @Test
    void theReleaseAssessmentRefusesToClaimReadinessWithoutRegressionEvidence() throws Exception {
        String ok = "result: SUCCESS\n[INFO] BUILD SUCCESS\n[INFO] Tests run: 134, Failures: 0, Errors: 0, Skipped: 0";
        String fewer = "result: SUCCESS\n[INFO] BUILD SUCCESS\n[INFO] Tests run: 100, Failures: 0, Errors: 0, Skipped: 0";
        String failing = "result: SUCCESS\n[INFO] BUILD SUCCESS\n[INFO] Tests run: 165, Failures: 2, Errors: 0, Skipped: 0";
        String manifest = "Added: 1\nModified: 1\nUntouched baseline files: 5 of 7";

        for (String after : List.of(fewer, failing, "BUILD SKIPPED")) {
            String answer = replay.complete(new ModelRequest("release-manager-change", "", "task",
                    Map.of(RegressionGate.BASELINE_REPORT, ok, SdlcWorkflows.BUILD_REPORT, after, BrownfieldWorkflows.CHANGE_MANIFEST, manifest),
                    List.of(), 1, false)).content();
            assertThat(answer).contains("NOT READY").doesNotContain("Ready with conditions");
        }
    }

    // ------------------------------------------------------------ guardrails and recovery

    @Test
    void anAgentReachingOutsideItsGrantIntoAnotherFeatureIsStoppedAndNothingIsApplied() throws IOException {
        replay.on("implementer-risk", request -> io.github.vineetsaharan.agents.model.ModelResponse.of(ArtifactBlocks.format(
                new Block(SRC + "auth/RiskEngine.java", "class RiskEngine { }"),
                new Block(SRC + "url/UrlService.java", "class UrlService { /* sneaky edit */ }"))));

        RunReport report = run();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("impl-auth-risk").contains("may not write").contains("url/UrlService.java");
        assertThat(report.nodeStates()).containsEntry(NodeId.of("apply-changes"), CANCELLED);
        assertThat(lf(h.workspace.read(SRC + "url/UrlService.java").orElseThrow()))
                .isEqualTo(lf(Files.readString(h.baselineRoot.resolve(SRC + "url/UrlService.java"), StandardCharsets.UTF_8)));
    }

    @Test
    void aBuildThatBreaksAfterTheChangeRollsTheWorkspaceBackToTheWorkingBaseline() throws IOException {
        var healthy = h.fakeBuild();
        RunReport report = h.run(BrownfieldWorkflows.standalone(h.resources(replay, path -> {
            boolean changed = Files.exists(path.resolve(SRC + "auth/RiskEngine.java"));
            return changed ? new BuildResult(false, 1, "[ERROR] COMPILATION ERROR in AuthService", Duration.ofSeconds(1)) : healthy.run(path);
        })));

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.nodeStates()).containsEntry(NodeId.of("regression-build"), ROLLED_BACK)
                .containsEntry(NodeId.of("release-readiness"), CANCELLED);
        assertThat(h.workspace.read(SRC + "auth/RiskEngine.java")).as("the new file was rolled back").isEmpty();
        assertThat(lf(h.workspace.read(SRC + "auth/AuthService.java").orElseThrow()))
                .isEqualTo(lf(Files.readString(h.baselineRoot.resolve(SRC + "auth/AuthService.java"), StandardCharsets.UTF_8)));
        assertThat(MetricsCalculator.compute(h.audit.records()).rollbacks()).isEqualTo(1);
    }

    @Test
    void aBaselineThatIsAlreadyBrokenStopsTheChangeBeforeItStarts() {
        RunReport report = h.run(BrownfieldWorkflows.standalone(h.resources(replay,
                path -> new BuildResult(false, 1, "[ERROR] test failures in baseline", Duration.ofSeconds(1)))));

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("baseline-check");
        assertThat(report.nodeStates()).containsEntry(NodeId.of("apply-changes"), CANCELLED);
        assertThat(h.workspace.read(SRC + "auth/RiskEngine.java")).isEmpty();
    }

    @Test
    void droppedTestsBlockTheReleaseEvenWhenEverythingThatRanPassed() {
        RunReport report = h.run(BrownfieldWorkflows.standalone(h.resources(replay, path -> {
            boolean changed = Files.exists(path.resolve(SRC + "auth/RiskEngine.java"));
            return new BuildResult(true, 0, "[INFO] Tests run: " + (changed ? 120 : 134) + ", Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS",
                    Duration.ofSeconds(1));
        })));

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.nodeStates()).containsEntry(NodeId.of("release-readiness"), FAILED);
        assertThat(h.auditOf("ATTEMPT_FAILED").stream().map(r -> r.data().get("reason")).toList())
                .anyMatch(reason -> reason.contains("fewer tests ran after the change (120) than before (134)"));
        assertThat(h.store.latest("docs/change-release-readiness.md")).isEmpty();
    }

    @Test
    void aStaleOrMissingImpactAnalysisCannotBeSkipped() {
        // The gate refuses any change step when there is no impact report at all.
        var gate = io.github.vineetsaharan.agents.analysis.ChangeScopeGate.create();
        var result = gate.check(new GateContext("run", NodeId.of("impl-auth-risk"),
                new io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore(java.time.Clock.systemUTC()),
                List.of(ProducedArtifact.of(SRC + "auth/RiskEngine.java", "x"))));

        assertThat(result.passed()).isFalse();
        assertThat(result.message()).contains("no impact analysis");
    }
}
