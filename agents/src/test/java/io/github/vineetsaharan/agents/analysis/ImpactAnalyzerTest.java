package io.github.vineetsaharan.agents.analysis;

import io.github.vineetsaharan.agents.workflow.RepositoryLocator;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.GateResult;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactAnalyzerTest {

    private static final String CHANGE = "Add risk-based step-up authentication to the existing login";
    private static final String SRC = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/";
    private static final String TEST_SRC = "shortener-service/src/test/java/io/github/vineetsaharan/shortener/";

    private static CodebaseModel baseline;
    private static String contract;
    private static ImpactReport report;

    @BeforeAll
    static void analyse() throws IOException {
        Path root = RepositoryLocator.root().resolve("scenarios/baseline");
        baseline = new CodebaseAnalyzer().analyze(root);
        contract = Files.readString(root.resolve("specs/shortener-api.yaml"), StandardCharsets.UTF_8);
        report = new ImpactAnalyzer("io.github.vineetsaharan.shortener").analyze(baseline, CHANGE, contract);
    }

    private ImpactReport analyse(String request) {
        return new ImpactAnalyzer("io.github.vineetsaharan.shortener").analyze(baseline, request, contract);
    }

    // ------------------------------------------------------------ the brownfield change

    @Test
    void findsTheCodeTheRequestNamesAndTreatsItsWholeFeaturePackageAsTheChangeArea() {
        assertThat(report.seeds()).contains("AuthController", "AuthService");
        assertThat(report.areaPackages()).containsExactly("io.github.vineetsaharan.shortener.auth");
        assertThat(report.areaClasses()).contains("AuthController", "AuthService", "TokenService", "User", "UserRepository",
                "PasswordPolicy", "SecurityConfig", "CurrentUser");
        assertThat(report.areaClasses()).noneMatch(name -> name.equals("UrlService") || name.equals("ClickRecorder"));
    }

    @Test
    void listsThePublicSurfaceAndTheContractPathsAffected() {
        assertThat(report.endpoints()).containsExactlyInAnyOrder(
                "POST /auth/register -> AuthController#register", "POST /auth/login -> AuthController#login");
        assertThat(report.contractPaths()).containsExactlyInAnyOrder("/auth/register", "/auth/login");
    }

    @Test
    void flagsOwnedStateAndConfigurationTheChangeIsLikelyToNeed() {
        assertThat(report.tables()).containsExactly("users");
        assertThat(report.configurationClasses()).containsExactly("ShortenerProperties");
    }

    @Test
    void identifiesCodeOutsideTheAreaThatDependsOnItSoItIsRegressionTested() {
        assertThat(report.outsideDependents()).containsKeys("UrlController", "AnalyticsController");
        assertThat(report.outsideDependents().get("UrlController")).contains("CurrentUser");
        assertThat(report.outsideDependents()).doesNotContainKeys("UrlService", "ClickRecorder", "UrlResolver");
    }

    @Test
    void findsTestsThatReachTheAreaOnlyByCallingItsEndpointsThroughAHelper() {
        assertThat(report.impactedTests()).contains("AuthApiTest", "PasswordPolicyTest", "ApiTestSupport");
        assertThat(report.impactedTests()).as("they sign in through /auth/login via ApiTestSupport")
                .contains("UrlApiTest", "AnalyticsApiTest");
        assertThat(report.impactedTests()).doesNotContain("CodeGenerationTest", "UrlValidatorTest", "UrlResolverTest", "ClickRecorderTest");
    }

    @Test
    void sayswhichPackagesAreNotAffectedAtAll() {
        assertThat(report.untouchedPackages()).containsExactly("io.github.vineetsaharan.shortener");
    }

    @Test
    void explainsWhyAHumanMustDecide() {
        assertThat(String.join(" ", report.highImpactReasons()))
                .contains("authentication").contains("users").contains("/auth/login").contains("schema migration");
    }

    @Test
    void definesAScopeThatCoversTheFeatureItsMigrationConfigContractAndTestsButNotOtherFeatures() {
        assertThat(report.scope()).contains(
                SRC + "auth/", TEST_SRC + "auth/", TEST_SRC + "support/",
                "shortener-service/src/main/resources/db/migration/",
                "shortener-service/src/main/resources/application.yml",
                SRC + "common/ShortenerProperties.java",
                "specs/shortener-api.yaml", "docs/");
        assertThat(report.scope()).noneMatch(entry -> entry.contains("/url/") || entry.contains("/analytics/"));
        assertThat(report.scope()).as("the build file and dependencies are not part of this change")
                .doesNotContain("shortener-service/pom.xml");
    }

    @Test
    void theRenderedReportCarriesTheScopeInAFormatLaterStepsCanReadBack() {
        String markdown = report.toMarkdown();

        assertThat(markdown).contains("# Impact analysis").contains("## Regression exposure").contains("## Machine-readable scope")
                .contains("Words used to find the affected code:");
        assertThat(ImpactReport.parseScope(markdown)).isEqualTo(report.scope());
    }

    // ------------------------------------------------------------ other requests

    @Test
    void aRequestAboutAnotherFeatureProducesAnotherArea() {
        ImpactReport analytics = analyse("Improve the click analytics country grouping");

        assertThat(analytics.areaPackages()).containsExactly("io.github.vineetsaharan.shortener.analytics");
        assertThat(analytics.scope()).anyMatch(entry -> entry.contains("/analytics/")).noneMatch(entry -> entry.contains("/auth/"));
        assertThat(analytics.tables()).isEmpty();
    }

    @Test
    void aRequestThatMatchesNothingSaysSoAndOpensOnlyTheDocs() {
        ImpactReport nothing = analyse("Do something about the quokkas");

        assertThat(nothing.seeds()).isEmpty();
        assertThat(nothing.areaPackages()).isEmpty();
        assertThat(nothing.scope()).containsExactly("docs/");
        assertThat(nothing.toMarkdown()).contains("(none)");
    }

    @Test
    void wordMatchingIsConservative() {
        ChangeIntent intent = ChangeIntent.of(CHANGE);

        assertThat(intent.terms()).contains("risk", "step", "authentication", "login").doesNotContain("the", "add", "to", "existing");
        assertThat(intent.relatesTo("AuthController")).isTrue();
        assertThat(intent.relatesTo("/auth/login")).isTrue();
        assertThat(intent.relatesTo("UrlService")).as("a short part like Url never matches by accident").isFalse();
        assertThat(intent.relatesTo("ClickRecorder")).isFalse();
    }

    // ------------------------------------------------------------ the scope gate

    private GateResult gate(InMemoryArtifactStore store, String... artifactNames) {
        List<ProducedArtifact> outputs = java.util.Arrays.stream(artifactNames).map(n -> ProducedArtifact.of(n, "x")).toList();
        return ChangeScopeGate.create().check(new GateContext("run", NodeId.of("impl"), store, outputs));
    }

    private InMemoryArtifactStore storeWith(String impactReport) {
        InMemoryArtifactStore store = new InMemoryArtifactStore(Clock.systemUTC());
        store.put(ChangeScopeGate.IMPACT_REPORT, impactReport, "tool", NodeId.of("impact"), List.of(), "");
        return store;
    }

    @Test
    void filesInsideThePredictedScopePass() {
        GateResult result = gate(storeWith(report.toMarkdown()), SRC + "auth/RiskEngine.java",
                "shortener-service/src/main/resources/db/migration/V2__x.sql", "specs/shortener-api.yaml",
                SRC + "common/ShortenerProperties.java", TEST_SRC + "auth/RiskEngineTest.java");

        assertThat(result.passed()).isTrue();
    }

    @Test
    void aFileOutsideItIsBlockedByNameAsScopeCreep() {
        GateResult result = gate(storeWith(report.toMarkdown()), SRC + "auth/RiskEngine.java", SRC + "url/UrlService.java",
                "shortener-service/pom.xml");

        assertThat(result.passed()).isFalse();
        assertThat(result.critical()).isFalse();
        assertThat(result.message()).contains("outside the scope predicted").contains("url/UrlService.java").contains("pom.xml")
                .doesNotContain("RiskEngine");
    }

    @Test
    void withoutAnImpactAnalysisNothingMayChange() {
        InMemoryArtifactStore empty = new InMemoryArtifactStore(Clock.systemUTC());

        GateResult result = gate(empty, SRC + "auth/RiskEngine.java");

        assertThat(result.passed()).isFalse();
        assertThat(result.message()).contains("no impact analysis");
    }

    @Test
    void aReportWithNoScopeBlocksEverything() {
        GateResult result = gate(storeWith("# Impact analysis\nnothing machine readable here"), "docs/x.md");

        assertThat(result.passed()).isFalse();
        assertThat(result.message()).contains("defines no scope");
    }
}
