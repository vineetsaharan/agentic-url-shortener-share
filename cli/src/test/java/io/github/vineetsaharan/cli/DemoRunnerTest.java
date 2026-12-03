package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DemoRunnerTest {

    @TempDir
    Path temp;

    private final Path repo = TestRepository.root();
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(captured, true, StandardCharsets.UTF_8);

    private DemoRunner runner(boolean buildPasses) {
        return new DemoRunner(out, workspace -> path -> buildPasses
                ? new BuildResult(true, 0, "[INFO] Tests run: 134, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS", Duration.ofSeconds(1))
                : new BuildResult(false, 1, "[ERROR] COMPILATION ERROR", Duration.ofSeconds(1)),
                Clock.systemUTC(), Sleeper.system());
    }

    private DemoRunner.Result run(Reviewer reviewer, boolean buildPasses, String name) {
        return runner(buildPasses).runGreenfield(repo, temp.resolve(name), reviewer, Duration.ofSeconds(30));
    }

    private String console() {
        return captured.toString(StandardCharsets.UTF_8);
    }

    private static ConsoleReviewer typing(String keystrokes) {
        return ConsoleReviewer.scripted(new ByteArrayInputStream(keystrokes.getBytes(StandardCharsets.UTF_8)), "tester");
    }

    // ------------------------------------------------------------ unattended demo mode

    @Test
    void anAutoApprovedRunSucceedsAndLeavesAVerifiedAuditLogAndAReport() throws IOException {
        DemoRunner.Result result = run(new AutoReviewer(), true, "run-auto");

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.verification().valid()).isTrue();
        assertThat(new FileAuditLog(result.auditFile(), Clock.systemUTC()).verify().valid()).as("log reloads and verifies").isTrue();
        assertThat(Files.isDirectory(result.runDirectory().resolve("workspace/shortener-service/src"))).isTrue();
        assertThat(Files.isRegularFile(result.runDirectory().resolve("workspace/pom.xml"))).isTrue();
    }

    @Test
    void demoApprovalsAreLabelledAsNotBeingHumanReviewEverywhereTheyAppear() throws IOException {
        DemoRunner.Result result = run(new AutoReviewer(), true, "run-labelled");

        String report = Files.readString(result.reportFile());
        List<AuditRecord> decisions = new FileAuditLog(result.auditFile(), Clock.systemUTC()).records().stream()
                .filter(r -> r.type().equals("APPROVAL_GRANTED")).toList();

        assertThat(console()).contains("DEMO MODE").contains("NOT human review");
        assertThat(decisions).isNotEmpty().allSatisfy(r -> assertThat(r.actor()).isEqualTo(AutoReviewer.APPROVER));
        assertThat(report).contains("granted automatically in demo mode").contains("not human review");
    }

    @Test
    void theReportCoversPlanOversightGuardrailsArtifactsMetricsAndAudit() throws IOException {
        DemoRunner.Result result = run(new AutoReviewer(), true, "run-report");

        String report = Files.readString(result.reportFile());

        assertThat(report).contains("# Run report: run-report").contains("**SUCCEEDED**")
                .contains("## Plan and outcome").contains("| impl-auth | Accounts, login, ownership | yes | SUCCEEDED |")
                .contains("## Human oversight").contains("| design | approved | demo-auto-reviewer |")
                .contains("## Guardrails and policy findings").contains("escalated to a human")
                .contains("## Artifacts").contains("`design-doc`").contains("`docs/release-readiness.md`")
                .contains("## Reliability").contains("Success rate: 100%")
                .contains("## Audit trail").contains("Hash chain: verified").contains("Head hash:");
    }

    @Test
    void documentsAndRecordsAreWrittenToTheRunFolderForInspection() throws IOException {
        DemoRunner.Result result = run(new AutoReviewer(), true, "run-docs");

        Path artifacts = result.runDirectory().resolve("artifacts");

        assertThat(Files.readString(artifacts.resolve("docs/release-readiness.md")))
                .contains("Ready with conditions").contains("Tests run: 134, Failures: 0, Errors: 0, Skipped: 0");
        assertThat(Files.readString(artifacts.resolve("build-report.md"))).contains("result: SUCCESS");
        assertThat(Files.readString(artifacts.resolve("design-doc.md"))).contains("# Design: URL shortener service");
        assertThat(Files.readString(artifacts.resolve("api-contract.yaml"))).contains("openapi: 3.0.3");
        assertThat(Files.readString(artifacts.resolve("requirement-brief.md"))).contains("Requirement brief");
        assertThat(Files.exists(artifacts.resolve("shortener-service"))).as("code lives in the workspace, not here").isFalse();
    }

    @Test
    void theReportGroupsGeneratedFilesAndShortensRepeatedFindings() throws IOException {
        DemoRunner.Result result = run(new AutoReviewer(), true, "run-grouped");

        String report = Files.readString(result.reportFile());

        assertThat(report).contains("| implementer-core (impl-core) |").contains("| test-engineer (test-design) |")
                .doesNotContain("| `shortener-service/src/main/java")
                .contains("more like it)");
        assertThat(report.lines().filter(line -> line.contains("[CHG-001]")).allMatch(line -> line.length() < 600)).isTrue();
    }

    @Test
    void repeatedPolicyFindingsAreSummarisedByTheirFirstOccurrence() {
        String message = "[CHG-001] one needs approval; [CHG-001] two needs approval; [CHG-001] three needs approval";

        assertThat(RunSummaryWriter.summarise(message)).isEqualTo("[CHG-001] one needs approval (and 2 more like it)");
        assertThat(RunSummaryWriter.summarise("[CHG-002] single finding")).isEqualTo("[CHG-002] single finding");
    }

    @Test
    void aFailingBuildEndsTheRunAsFailedAndTheWorkspaceIsRolledBackToTheScaffold() throws IOException {
        DemoRunner.Result result = run(new AutoReviewer(), false, "run-build-fails");

        assertThat(result.report().status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.report().reason()).contains("build-and-test").contains("COMPILATION ERROR");
        assertThat(Files.exists(result.runDirectory().resolve("workspace/shortener-service"))).isFalse();
        assertThat(Files.isRegularFile(result.runDirectory().resolve("workspace/pom.xml"))).isTrue();
        assertThat(Files.readString(result.reportFile())).contains("**FAILED**").contains("ROLLED_BACK");
    }

    // ------------------------------------------------------------ a human at the console

    @Test
    void aHumanCanRejectWithAReasonAndThenApprove() throws IOException {
        DemoRunner.Result result = run(typing("r\nadd rate limiting\n" + "a\n".repeat(12)), true, "run-human");

        String report = Files.readString(result.reportFile());

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report).contains("| design | rejected | tester | add rate limiting |")
                .contains("| design | approved | tester |")
                .doesNotContain("demo mode");
        assertThat(console()).contains("APPROVAL NEEDED").contains("Rejected by tester").contains("Approved by tester");
    }

    @Test
    void theReviewerCanInspectProposedArtifactsBeforeDeciding() {
        DemoRunner.Result result = run(typing("v 1\nv 99\nwhat\n" + "a\n".repeat(12)), true, "run-view");

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(console()).contains("---- design-doc ----").contains("# Design: URL shortener service")
                .contains("Give an artifact number between 1 and 1").contains("Type a, r, s");
    }

    @Test
    void typingStopSafeStopsTheRunWithoutApprovingAnything() throws IOException {
        DemoRunner.Result result = run(typing("s\n"), true, "run-stop");

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(result.report().reason()).contains("stopped by tester");
        assertThat(Files.readString(result.reportFile())).contains("**STOPPED**").contains("No approval decisions were recorded");
        assertThat(result.verification().valid()).isTrue();
    }

    @Test
    void noTerminalInputStopsTheRunInsteadOfApprovingByDefault() {
        DemoRunner.Result result = run(typing(""), true, "run-eof");

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(result.report().reason()).contains("no terminal input");
    }
}
