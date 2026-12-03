package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.analysis.VaguenessAnalyzer;
import io.github.vineetsaharan.agents.model.ScriptedModelProvider;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.engine.Question;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.github.vineetsaharan.orchestrator.run.NodeState.SKIPPED;
import static io.github.vineetsaharan.orchestrator.run.NodeState.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The plan is not known at the start: it is decided by the request, by a person's answers, and by a person's approval. */
class AmbiguousWorkflowTest {

    private static final String SRC = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/";

    @TempDir
    Path temp;

    private ScenarioHarness h;
    private ScriptedModelProvider replay;

    @BeforeEach
    void setUp() {
        h = new ScenarioHarness(temp);
        replay = AmbiguousReplay.provider(h.baselineRoot, h.repo);
        h.answers = AmbiguousReplay.DEMO_ANSWERS;
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private RunReport run(String request) throws IOException {
        AmbiguousWorkflows.seedInputs(h.store, request, h.baselineContract(), h.baselineManifest());
        return h.run(AmbiguousWorkflows.create(h.resources(replay, h.fakeBuild())));
    }

    private static String lf(String text) {
        return text.replace("\r\n", "\n");
    }

    // ------------------------------------------------------------ a vague request

    @Test
    void aVagueRequestIsClarifiedByAPersonAndGrowsIntoTheFullChangePlan() throws IOException {
        RunReport report = run(AmbiguousReplay.VAGUE_REQUEST);

        assertThat(report.status()).as(report.reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).as("3 nodes at the start, 11 added by the approved plan").hasSize(14);
        assertThat(report.nodeStates().values()).containsOnly(SUCCEEDED);
        assertThat(h.questionsAsked).hasSize(1);
        assertThat(h.questionsAsked.get(0).questions()).extracting(Question::id)
                .containsExactly("threat", "friction", "delivery", "passwordless");
    }

    @Test
    void theAnswersAreRecordedAsDecisionLineageAndShapeTheChangeThatIsAnalysed() throws IOException {
        run(AmbiguousReplay.VAGUE_REQUEST);

        AuditRecord answered = h.auditOf("CLARIFICATION_ANSWERED").get(0);
        assertThat(answered.actor()).isEqualTo("test-person");
        assertThat(answered.data()).containsEntry("answer.friction", AmbiguousWorkflows.RISKY_ONLY)
                .containsEntry("answer.threat", "account takeover from an unfamiliar device");

        String resolved = h.text(AmbiguousWorkflows.RESOLVED);
        assertThat(resolved).contains("Original request: Make login more secure").contains("Change: Add risk-based step-up authentication");
        assertThat(h.text(BrownfieldWorkflows.CHANGE_SPEC)).startsWith("## 0. Decisions that shaped this change")
                .contains("Make login more secure").contains("friction: " + AmbiguousWorkflows.RISKY_ONLY);
        assertThat(h.text(BrownfieldWorkflows.IMPACT_REPORT)).contains("AuthController").contains("risk-based step-up authentication");
        assertThat(h.store.lineage(h.store.latest("docs/change-release-readiness.md").orElseThrow().ref()).stream().map(v -> v.name()))
                .contains(AmbiguousWorkflows.RESOLVED, AmbiguousWorkflows.CLARIFICATIONS, BrownfieldWorkflows.CHANGE_REQUEST);
    }

    @Test
    void thePersonSawExactlyWhichNodesWouldBeAddedBeforeApprovingThePlan() throws IOException {
        run(AmbiguousReplay.VAGUE_REQUEST);

        var planApproval = h.approvalRequests.stream().filter(r -> r.nodeId().value().equals("decide-plan")).findFirst().orElseThrow();
        assertThat(planApproval.planSummary()).contains("+ impact-analysis after [decide-plan]")
                .contains("+ change-design", "+ contract-update", "+ impl-schema", "+ impl-auth-risk", "+ test-update",
                        "+ apply-changes", "+ regression-build", "+ docs-update", "+ release-readiness", "+ baseline-check");
        assertThat(planApproval.planSummary().lines().count()).isEqualTo(11);
        assertThat(h.auditOf("PLAN_PROPOSED")).hasSize(1);
        assertThat(h.auditOf("PLAN_EXTENDED")).hasSize(1);
        assertThat(h.auditOf("PLAN_EXTENDED").get(0).data().get("because_of")).contains("resolved-requirement@1", "plan-proposal@1");
    }

    @Test
    void theExtendedRunStillEndsWithTheSameVerifiedProductAsTheDirectChange() throws IOException {
        run(AmbiguousReplay.VAGUE_REQUEST);

        String live = lf(Files.readString(h.repo.resolve(SRC + "auth/RiskEngine.java"), StandardCharsets.UTF_8));
        assertThat(lf(h.workspace.read(SRC + "auth/RiskEngine.java").orElseThrow())).isEqualTo(live);
        assertThat(h.text(SdlcWorkflows.BUILD_REPORT)).contains("Tests run: 165");
        assertThat(h.audit.verify().valid()).isTrue();
    }

    // ------------------------------------------------------------ a specific request

    @Test
    void aSpecificRequestSkipsTheQuestionsAndPlansDirectly() throws IOException {
        RunReport report = run(BrownfieldReplay.changeRequest());

        assertThat(report.status()).as(report.reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).containsEntry(NodeId.of("clarify"), SKIPPED).hasSize(14);
        assertThat(h.questionsAsked).as("nobody was bothered").isEmpty();
        assertThat(h.auditOf("NODE_SKIPPED")).singleElement().satisfies(r -> {
            assertThat(r.nodeId()).isEqualTo("clarify");
            assertThat(r.data().get("reason")).contains("specific enough");
        });
        assertThat(h.text(AmbiguousWorkflows.RESOLVED)).contains("no questions were needed");
    }

    // ------------------------------------------------------------ answers the system has no plan for

    @Test
    void answersWithNoRecordedPlanAreHandedBackToAPersonInsteadOfGuessing() throws IOException {
        h.answers = Map.of("threat", "weak or reused passwords", "friction", "on every sign-in",
                "delivery", "SMS", "passwordless", "yes, as the main goal");

        RunReport report = run(AmbiguousReplay.VAGUE_REQUEST);

        assertThat(report.status()).as(report.reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).as("the plan grew by one node only").hasSize(4)
                .containsEntry(NodeId.of("manual-planning"), SUCCEEDED);
        assertThat(h.text("docs/manual-planning-needed.md")).contains("not turned into automated work").contains("Make login more secure");
        assertThat(h.workspace.read(SRC + "auth/RiskEngine.java")).as("no code was changed").isEmpty();
        var planApproval = h.approvalRequests.stream().filter(r -> r.nodeId().value().equals("decide-plan")).findFirst().orElseThrow();
        assertThat(planApproval.planSummary()).contains("+ manual-planning [high-impact]");
    }

    // ------------------------------------------------------------ the person can refuse the plan

    @Test
    void aRejectedPlanAddsNothingAndTheDecisionIsMadeAgain() throws IOException {
        h.rejectOnce.put("decide-plan", "I want to see the plan again");

        RunReport report = run(AmbiguousReplay.VAGUE_REQUEST);

        assertThat(report.status()).as(report.reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(h.auditOf("APPROVAL_REJECTED")).singleElement().satisfies(r -> assertThat(r.nodeId()).isEqualTo("decide-plan"));
        assertThat(h.auditOf("PLAN_PROPOSED")).as("proposed again after the rejection").hasSize(2);
        assertThat(h.auditOf("PLAN_EXTENDED")).as("but only applied once").hasSize(1);
        assertThat(h.questionsAsked).as("the person was not asked the questions again").hasSize(1);
    }

    // ------------------------------------------------------------ the decision rules

    @Test
    void theDecisionRulesAreExplicitAndConservative() {
        Map<String, String> good = AmbiguousReplay.DEMO_ANSWERS;

        assertThat(AmbiguousWorkflows.decide("anything", good).path()).isEqualTo(AmbiguousWorkflows.RISK_BASED);
        assertThat(AmbiguousWorkflows.decide("anything", withAnswer(good, "threat", "credential stuffing with leaked passwords")).path())
                .isEqualTo(AmbiguousWorkflows.RISK_BASED);
        assertThat(AmbiguousWorkflows.decide("anything", withAnswer(good, "threat", "weak or reused passwords")).path())
                .isEqualTo(AmbiguousWorkflows.MANUAL);
        assertThat(AmbiguousWorkflows.decide("anything", withAnswer(good, "friction", "on every sign-in")).path())
                .isEqualTo(AmbiguousWorkflows.MANUAL);
        assertThat(AmbiguousWorkflows.decide("anything", withAnswer(good, "passwordless", "yes, as the main goal")).path())
                .isEqualTo(AmbiguousWorkflows.MANUAL);
        assertThat(AmbiguousWorkflows.decide("Add risk-based step-up authentication to the login", Map.of()).path())
                .isEqualTo(AmbiguousWorkflows.RISK_BASED);
        assertThat(AmbiguousWorkflows.decide("Make login more secure", Map.of()).path()).isEqualTo(AmbiguousWorkflows.MANUAL);
        assertThat(AmbiguousWorkflows.decide("Make login more secure", good).statement()).contains("login").contains("authentication");
    }

    private static Map<String, String> withAnswer(Map<String, String> base, String id, String value) {
        Map<String, String> copy = new java.util.LinkedHashMap<>(base);
        copy.put(id, value);
        return copy;
    }

    // ------------------------------------------------------------ vagueness and questions

    @Test
    void vaguenessIsScoredByReadableRulesAndExplained() {
        var vague = VaguenessAnalyzer.analyze("Make login more secure");
        var specific = VaguenessAnalyzer.analyze("Add risk-based step-up authentication to the existing login");

        assertThat(vague.score()).isEqualTo(80);
        assertThat(vague.needsClarification()).isTrue();
        assertThat(vague.findings()).extracting(VaguenessAnalyzer.Finding::code)
                .containsExactly("VAGUE-QUALITY", "NO-MECHANISM", "NO-CRITERION", "TOO-SHORT");
        assertThat(specific.score()).isEqualTo(15);
        assertThat(specific.needsClarification()).isFalse();
        assertThat(specific.findings()).extracting(VaguenessAnalyzer.Finding::code).containsExactly("NO-CRITERION");
    }

    @Test
    void measurableTargetsAndNamedMechanismsLowerTheScore() {
        assertThat(VaguenessAnalyzer.analyze("Require a one-time code within 5 minutes for sign-ins from new devices").score()).isZero();
        assertThat(VaguenessAnalyzer.analyze("Improve the system").score()).isGreaterThanOrEqualTo(VaguenessAnalyzer.CLARIFY_THRESHOLD);
        assertThat(VaguenessAnalyzer.analyze("Make everything better").needsClarification()).isTrue();
    }

    @Test
    void theScoreSurvivesBeingWrittenIntoTheReport() {
        var report = VaguenessAnalyzer.analyze("Make login more secure");

        assertThat(report.toMarkdown()).contains("score: 80").contains("[NO-MECHANISM] +30").contains("so the request will be clarified");
        assertThat(VaguenessAnalyzer.parseScore(report.toMarkdown())).isEqualTo(80);
        assertThat(VaguenessAnalyzer.parseScore("no score here")).isEqualTo(-1);
    }

    @Test
    void theRecordedQuestionsParseAndMalformedOnesAreRejected() {
        String recorded = io.github.vineetsaharan.agents.artifact.ArtifactBlocks.parse(
                new String(readResource("/recordings/ambiguous/clarifier.md"), StandardCharsets.UTF_8)).get(0).content();

        List<Question> questions = QuestionFormat.parse(recorded);

        assertThat(questions).hasSize(4);
        assertThat(questions.get(1).options()).containsExactly(AmbiguousWorkflows.RISKY_ONLY, "on every sign-in", "none, passwords only");
        assertThat(questions.get(0).context()).contains("Different threats");
        assertThat(QuestionFormat.parse("id: note\ntext: Anything else?").get(0).options()).isEmpty();
        assertThatThrownBy(() -> QuestionFormat.parse("text: no id here")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QuestionFormat.parse("just chatter")).isInstanceOf(IllegalArgumentException.class);
    }

    private static byte[] readResource(String path) {
        try (var in = AmbiguousWorkflowTest.class.getResourceAsStream(path)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
