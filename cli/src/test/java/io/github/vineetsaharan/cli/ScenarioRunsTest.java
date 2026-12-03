package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.workflow.AmbiguousReplay;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The brownfield and ambiguous scenarios through the command-line runner, with people played by scripted keystrokes. */
class ScenarioRunsTest {

    private static final String RISK_ENGINE = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/auth/RiskEngine.java";

    @TempDir
    Path temp;

    private final Path repo = TestRepository.root();
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(captured, true, StandardCharsets.UTF_8);

    /** 134 tests before the change and 165 once the new code is in the workspace. */
    private DemoRunner runner() {
        return new DemoRunner(out, workspace -> path -> {
            int tests = Files.exists(path.resolve(RISK_ENGINE)) ? 165 : 134;
            return new BuildResult(true, 0, "[INFO] Tests run: " + tests + ", Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS",
                    Duration.ofSeconds(1));
        }, Clock.systemUTC(), Sleeper.system());
    }

    private String console() {
        return captured.toString(StandardCharsets.UTF_8);
    }

    private static ConsoleReviewer typing(String keystrokes) {
        return ConsoleReviewer.scripted(new ByteArrayInputStream(keystrokes.getBytes(StandardCharsets.UTF_8)), "tester");
    }

    private DemoRunner.Result brownfield(Reviewer reviewer, String name) {
        return runner().runBrownfield(repo, temp.resolve(name), reviewer, Duration.ofSeconds(60));
    }

    private DemoRunner.Result ambiguous(String request, Reviewer reviewer, String name) {
        return runner().runAmbiguous(repo, temp.resolve(name), request, reviewer, Duration.ofSeconds(60));
    }

    // ------------------------------------------------------------ brownfield

    @Test
    void anAutoApprovedBrownfieldRunChangesTheExistingSystemAndLeavesTheEvidence() throws IOException {
        DemoRunner.Result result = brownfield(new AutoReviewer(), "bf-auto");

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.verification().valid()).isTrue();
        assertThat(Files.isRegularFile(result.runDirectory().resolve("workspace").resolve(RISK_ENGINE))).isTrue();
        Path artifacts = result.runDirectory().resolve("artifacts");
        assertThat(Files.readString(artifacts.resolve("impact-report.md"))).contains("# Impact analysis").contains("Machine-readable scope");
        assertThat(Files.readString(artifacts.resolve("change-manifest.md"))).contains("ADDED").contains("MODIFIED");
        assertThat(Files.readString(artifacts.resolve("docs/change-release-readiness.md")))
                .contains("Ready with conditions").contains("Tests added: 31");
        assertThat(Files.readString(artifacts.resolve("specs/shortener-api.yaml"))).contains("/auth/login/verify");
        assertThat(Files.exists(artifacts.resolve("shortener-service"))).isFalse();
    }

    @Test
    void theBrownfieldReportShowsPlanOversightGuardrailsAndRegressionEvidence() throws IOException {
        DemoRunner.Result result = brownfield(new AutoReviewer(), "bf-report");

        String report = Files.readString(result.reportFile());

        assertThat(report).contains("# Run report: bf-report").contains("**SUCCEEDED**")
                .contains("| baseline-check | Build and test the system before touching it |")
                .contains("| impl-auth-risk | Implement the change in the affected feature | yes | SUCCEEDED |")
                .contains("| change-design | approved | demo-auto-reviewer |")
                .contains("| contract-update | escalated to a human | policy |")
                .contains("`impact-report`").contains("`change-manifest`").contains("`baseline-report`").contains("`build-report`")
                .contains("Hash chain: verified");
        assertThat(report).as("all code is summarised, not listed file by file").doesNotContain("| `shortener-service/src/main/java");
        assertThat(report).as("the manifest that is named is the one this run wrote")
                .contains("(listed with hashes in `change-manifest`)").doesNotContain("assembly-manifest");
    }

    // ------------------------------------------------------------ ambiguous: a person at the keyboard

    @Test
    void aPersonAnswersTheQuestionsReviewsThePlanAndApprovesIt() throws IOException {
        DemoRunner.Result result = ambiguous("Make login more secure", typing("1\n1\n1\n1\n" + "a\n".repeat(20)), "amb-person");

        String report = Files.readString(result.reportFile());

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(console()).contains("QUESTIONS FOR YOU").contains("Which threat should this change protect against most?")
                .contains("1. account takeover from an unfamiliar device").contains("Answers recorded for tester")
                .contains("Approving also ADDS THESE STEPS to the plan:").contains("+ impact-analysis after [decide-plan]");
        assertThat(report).contains("Questions at clarify were answered by tester")
                .contains("friction: only when the sign-in looks risky")
                .contains("The plan grew at decide-plan").contains("+ release-readiness")
                .doesNotContain("demo mode");
        assertThat(result.report().nodeStates()).hasSize(14);
    }

    @Test
    void theReviewerCanTypeAnOptionInsteadOfANumberAndMistakesArePromptedAgain() {
        String keystrokes = "9\nbanana\naccount takeover from an unfamiliar device\n1\n2\n1\n" + "a\n".repeat(20);

        DemoRunner.Result result = ambiguous("Make login more secure", typing(keystrokes), "amb-typing");

        assertThat(console()).contains("Please choose one of the options (1-3).");
        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void answersThatHavePlanAreHandedBackToAPersonAndNothingIsChanged() throws IOException {
        // threat 3 (weak passwords), friction 2 (every sign-in), delivery 2, passwordless 2 (yes)
        DemoRunner.Result result = ambiguous("Make login more secure", typing("3\n2\n2\n2\n" + "a\n".repeat(5)), "amb-manual");

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.report().nodeStates()).hasSize(4);
        assertThat(Files.readString(result.runDirectory().resolve("artifacts/docs/manual-planning-needed.md")))
                .contains("not turned into automated work");
        assertThat(Files.exists(result.runDirectory().resolve("workspace").resolve(RISK_ENGINE))).isFalse();
        assertThat(console()).contains("+ manual-planning [high-impact]");
    }

    @Test
    void refusingThePlanStopsTheRunWithNothingAdded() throws IOException {
        DemoRunner.Result result = ambiguous("Make login more secure", typing("1\n1\n1\n1\ns\n"), "amb-stop");

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(result.report().nodeStates()).hasSize(3);
        assertThat(Files.readString(result.reportFile())).doesNotContain("The plan grew");
    }

    @Test
    void noTerminalInputWhileAskedQuestionsStopsTheRunInsteadOfGuessing() {
        DemoRunner.Result result = ambiguous("Make login more secure", typing(""), "amb-eof");

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(result.report().reason()).contains("no terminal input available to answer clarify");
    }

    // ------------------------------------------------------------ ambiguous: unattended and specific

    @Test
    void demoModeAnswersAreLabelledAsAutomaticEverywhere() throws IOException {
        DemoRunner.Result result = ambiguous("Make login more secure", new AutoReviewer(AmbiguousReplay.DEMO_ANSWERS), "amb-auto");

        String report = Files.readString(result.reportFile());

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(console()).contains("questions are answered automatically by 'demo-auto-answerer'").contains("[auto-answered] clarify");
        assertThat(report).contains("were answered by demo-auto-answerer")
                .contains("these answers were supplied automatically in demo mode")
                .contains("granted automatically in demo mode");
    }

    @Test
    void withoutCannedAnswersTheAutomaticReviewerStopsRatherThanInventsAnswers() {
        DemoRunner.Result result = ambiguous("Make login more secure", new AutoReviewer(), "amb-no-answers");

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(result.report().reason()).contains("no automatic answer for question 'threat'");
    }

    @Test
    void aSpecificRequestNeedsNoQuestionsAndTheReportSaysItWasSkipped() throws IOException {
        DemoRunner.Result result = ambiguous("Add risk-based step-up authentication to the existing login", new AutoReviewer(), "amb-specific");

        String report = Files.readString(result.reportFile());

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report).contains("**clarify was skipped**").contains("specific enough")
                .contains("| clarify | Ask a person the questions that decide the plan | no | SKIPPED |");
        assertThat(console()).doesNotContain("QUESTIONS FOR YOU");
    }
}
