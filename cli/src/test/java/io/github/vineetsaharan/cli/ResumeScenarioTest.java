package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.orchestrator.audit.AuditIntegrityException;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.ClarificationRequest;
import io.github.vineetsaharan.orchestrator.engine.Question;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.persistence.InMemoryRunJournal;
import io.github.vineetsaharan.orchestrator.persistence.RunRecord;
import io.github.vineetsaharan.orchestrator.persistence.RunSnapshot;
import io.github.vineetsaharan.orchestrator.persistence.StoredRunStatus;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real scenarios, real workspace, real audit log: the process "dies" while a person is being asked to approve the last high
 * impact step, and a second runner picks the run up from the journal and the files the first one left behind.
 */
class ResumeScenarioTest {

    private static final Clock CLOCK = Clock.systemUTC();
    private static final String RISK_ENGINE = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/auth/RiskEngine.java";
    private static final String REQUEST = "Make login more secure";
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @TempDir
    Path temp;

    private final Path repo = TestRepository.root();
    private final PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

    private DemoRunner runner(InMemoryRunJournal journal) {
        return new DemoRunner(out, workspace -> path -> {
            int tests = Files.exists(path.resolve(RISK_ENGINE)) ? 165 : 134;
            return new BuildResult(true, 0, "[INFO] Tests run: " + tests + ", Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS",
                    Duration.ofSeconds(1));
        }, CLOCK, Sleeper.system(), journal);
    }

    /** Answers every question with its first option and approves everything except {@code blockAt}, which it leaves pending. */
    private static final class ScriptedReviewer implements Reviewer {

        final String blockAt;
        final CountDownLatch blocked = new CountDownLatch(1);
        volatile Session session;
        private volatile boolean open = true;
        private Thread thread;

        ScriptedReviewer(String blockAt) {
            this.blockAt = blockAt;
        }

        @Override
        public void attach(Session attached) {
            session = attached;
            thread = Thread.ofPlatform().daemon().start(() -> {
                while (open) {
                    try {
                        for (ClarificationRequest request : attached.clarifications().pending(attached.runId())) {
                            Map<String, String> answers = new LinkedHashMap<>();
                            for (Question question : request.questions()) {
                                answers.put(question.id(), question.options().get(0));
                            }
                            try {
                                attached.clarifications().answer(attached.runId(), request.nodeId(), "tester", answers);
                            } catch (IllegalStateException | IllegalArgumentException ignored) {
                                // already answered or withdrawn
                            }
                        }
                        for (ApprovalRequest request : attached.broker().pending(attached.runId())) {
                            if (request.nodeId().value().equals(blockAt)) {
                                blocked.countDown();
                                continue;
                            }
                            try {
                                attached.broker().approve(attached.runId(), request.nodeId(), "tester", "ok");
                            } catch (IllegalStateException ignored) {
                                // withdrawn between listing and deciding
                            }
                        }
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
        }

        @Override
        public void close() {
            open = false;
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    /** What is left behind when the first process dies: the journal's contents and a frozen copy of the run directory. */
    private record Wreckage(String runId, RunSnapshot snapshot, Path runDirectory) { }

    private Wreckage crashWhileWaitingToApprove(String scenario, String node) throws Exception {
        String runId = scenario + "-resume";
        Path directory = temp.resolve("process-1").resolve(runId);
        Files.createDirectories(directory);
        InMemoryRunJournal journal = new InMemoryRunJournal();
        journal.register(RunRecord.started(runId, scenario, REQUEST, "tester", CLOCK.instant(), directory.toString()));
        ScriptedReviewer reviewer = new ScriptedReviewer(node);
        DemoRunner runner = runner(journal);

        CompletableFuture<DemoRunner.Result> running = CompletableFuture.supplyAsync(() -> switch (scenario) {
            case "greenfield" -> runner.runGreenfield(repo, directory, reviewer, TIMEOUT);
            case "brownfield" -> runner.runBrownfield(repo, directory, reviewer, TIMEOUT);
            default -> runner.runAmbiguous(repo, directory, REQUEST, reviewer, TIMEOUT);
        });
        assertThat(reviewer.blocked.await(60, TimeUnit.SECONDS)).as("run reached the approval of " + node).isTrue();

        RunSnapshot snapshot = journal.load(runId);
        Path frozen = temp.resolve("after-crash").resolve(runId);
        copyTree(directory, frozen);

        reviewer.session.control().stop("test cleanup", "test");
        running.get(60, TimeUnit.SECONDS);
        return new Wreckage(runId, snapshot, frozen);
    }

    private DemoRunner.Result resume(String scenario, Wreckage wreckage, InMemoryRunJournal journal) {
        journal.register(wreckage.snapshot().run());
        wreckage.snapshot().nodes().forEach(node -> journal.nodeState(wreckage.runId(), node));
        wreckage.snapshot().artifacts().forEach(version -> journal.artifact(wreckage.runId(), version));
        journal.markAllRunningInterrupted("process died");
        journal.markResumed(wreckage.runId());
        return runner(journal).resume(scenario, repo, wreckage.runDirectory(), wreckage.snapshot(), new ScriptedReviewer(null), TIMEOUT);
    }

    private static List<AuditRecord> audit(DemoRunner.Result result) {
        return new FileAuditLog(result.auditFile(), CLOCK).records();
    }

    private static long count(List<AuditRecord> records, String type, String node) {
        return records.stream().filter(r -> r.type().equals(type) && (node == null || node.equals(r.nodeId()))).count();
    }

    private static void copyTree(Path from, Path to) {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------ tests

    @Test
    void aGreenfieldRunThatDiedAtTheFinalApprovalFinishesWithoutRedoingEarlierWork() throws Exception {
        Wreckage wreckage = crashWhileWaitingToApprove("greenfield", "release-readiness");
        assertThat(wreckage.snapshot().states()).containsEntry(NodeId.of("release-readiness"), NodeState.AWAITING_APPROVAL)
                .containsEntry(NodeId.of("build-and-test"), NodeState.SUCCEEDED);

        InMemoryRunJournal journal = new InMemoryRunJournal();
        DemoRunner.Result result = resume("greenfield", wreckage, journal);
        List<AuditRecord> records = audit(result);

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.verification().valid()).isTrue();
        assertThat(count(records, "RUN_STARTED", null)).isEqualTo(1);
        assertThat(count(records, "RUN_RESUMED", null)).isEqualTo(1);
        assertThat(count(records, "ATTEMPT_STARTED", "requirements")).as("finished work is not repeated").isEqualTo(1);
        assertThat(count(records, "ATTEMPT_STARTED", "assemble")).isEqualTo(1);
        assertThat(count(records, "ATTEMPT_STARTED", "release-readiness")).as("the interrupted node ran again").isEqualTo(2);
        assertThat(count(records, "APPROVAL_GRANTED", "release-readiness")).as("a fresh approval was asked for").isEqualTo(1);
        assertThat(journal.find(wreckage.runId()).orElseThrow().status()).isEqualTo(StoredRunStatus.SUCCEEDED);
        assertThat(journal.find(wreckage.runId()).orElseThrow().resumeCount()).isEqualTo(1);
        assertThat(Files.readString(result.runDirectory().resolve("artifacts/docs/release-readiness.md"))).contains("Ready");
    }

    @Test
    void aBrownfieldRunThatDiedAtTheFinalApprovalKeepsTheChangeItAlreadyApplied() throws Exception {
        Wreckage wreckage = crashWhileWaitingToApprove("brownfield", "release-readiness");
        assertThat(wreckage.snapshot().states()).containsEntry(NodeId.of("apply-changes"), NodeState.SUCCEEDED)
                .containsEntry(NodeId.of("release-readiness"), NodeState.AWAITING_APPROVAL);

        DemoRunner.Result result = resume("brownfield", wreckage, new InMemoryRunJournal());
        List<AuditRecord> records = audit(result);

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(count(records, "ATTEMPT_STARTED", "apply-changes")).as("the change is applied once, not twice").isEqualTo(1);
        assertThat(count(records, "ATTEMPT_STARTED", "baseline-check")).isEqualTo(1);
        assertThat(Files.isRegularFile(result.runDirectory().resolve("workspace").resolve(RISK_ENGINE))).isTrue();
        assertThat(result.verification().valid()).isTrue();
    }

    @Test
    void anAmbiguousRunReplaysTheApprovedPlanGrowthAndKeepsTheAnswersItWasGiven() throws Exception {
        Wreckage wreckage = crashWhileWaitingToApprove("ambiguous", "release-readiness");

        DemoRunner.Result result = resume("ambiguous", wreckage, new InMemoryRunJournal());
        List<AuditRecord> records = audit(result);

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.report().nodeStates()).as("the same 14 nodes an uninterrupted run ends with").hasSize(14);
        assertThat(count(records, "PLAN_EXTENDED", "decide-plan")).as("approved once, replayed not re-approved").isEqualTo(1);
        assertThat(count(records, "CLARIFICATION_REQUESTED", null)).as("nobody is asked the questions again").isEqualTo(1);
        AuditRecord resumed = records.stream().filter(r -> r.type().equals("RUN_RESUMED")).findFirst().orElseThrow();
        assertThat(resumed.data().get("plan_replayed")).contains("release-readiness");
        assertThat(result.verification().valid()).isTrue();
    }

    @Test
    void aTamperedAuditLogStopsTheResumeBeforeAnythingIsAppended() throws Exception {
        Wreckage wreckage = crashWhileWaitingToApprove("greenfield", "release-readiness");
        Path audit = wreckage.runDirectory().resolve("audit.jsonl");
        String original = Files.readString(audit);
        Files.writeString(audit, original.replaceFirst("\"type\":\"RUN_STARTED\"", "\"type\":\"RUN_STARTEX\""));

        assertThatThrownBy(() -> resume("greenfield", wreckage, new InMemoryRunJournal()))
                .isInstanceOf(AuditIntegrityException.class);
    }

    @Test
    void aJournaledRunWithoutAJournalCannotBeResumedByAccident() throws Exception {
        Wreckage wreckage = crashWhileWaitingToApprove("greenfield", "release-readiness");

        assertThatThrownBy(() -> new DemoRunner(out, workspace -> path -> null, CLOCK, Sleeper.system())
                .resume("greenfield", repo, wreckage.runDirectory(), wreckage.snapshot(), new ScriptedReviewer(null), TIMEOUT))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("journal");
    }
}
