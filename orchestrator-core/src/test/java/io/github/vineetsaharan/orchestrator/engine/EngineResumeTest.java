package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import io.github.vineetsaharan.orchestrator.persistence.InMemoryRunJournal;
import io.github.vineetsaharan.orchestrator.persistence.JournalingArtifactStore;
import io.github.vineetsaharan.orchestrator.persistence.JournalingTransitionListener;
import io.github.vineetsaharan.orchestrator.persistence.RunJournal;
import io.github.vineetsaharan.orchestrator.persistence.RunRecord;
import io.github.vineetsaharan.orchestrator.persistence.RunSnapshot;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A "crash" is simulated by freezing what a dying process would have left behind (the journal and the audit file) while a
 * node is mid-flight, then resuming on a second engine that shares nothing in memory with the first.
 */
class EngineResumeTest {

    private static final String RUN = "run-resume";
    private static final Clock CLOCK = Clock.systemUTC();
    private static final EngineConfig CONFIG = new EngineConfig(100, Duration.ofSeconds(20));

    @TempDir
    Path dir;

    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile boolean reviewing;
    private ApprovalBroker liveApprovals;

    @AfterEach
    void tearDown() {
        reviewing = false;
        release.countDown();
    }

    /** One life of the orchestrator process: its own audit file, artifact store and engine, wired to a journal. */
    private final class Process {
        final FileAuditLog audit;
        final InMemoryArtifactStore memory = new InMemoryArtifactStore(CLOCK);
        final ApprovalBroker approvals = new ApprovalBroker(CLOCK);
        final WorkflowEngine engine;

        Process(Path auditFile, RunJournal journal, Workflow workflow) {
            audit = new FileAuditLog(auditFile, CLOCK);
            engine = new WorkflowEngine(RUN, workflow, new JournalingArtifactStore(memory, journal, RUN), audit, approvals,
                    new ClarificationBroker(CLOCK), CONFIG, CLOCK, duration -> { });
            engine.run().addListener(new JournalingTransitionListener(journal, engine.run()));
            liveApprovals = approvals;
        }

        List<String> types() {
            return audit.records().stream().map(AuditRecord::type).toList();
        }
    }

    // ------------------------------------------------------------ helpers

    private static WorkflowGraph chain(String... ids) {
        WorkflowGraph.Builder builder = WorkflowGraph.builder();
        for (int i = 0; i < ids.length; i++) {
            if (i == 0) {
                builder.node(ids[i], ids[i], false);
            } else {
                builder.node(ids[i], ids[i], false, ids[i - 1]);
            }
        }
        return builder.build();
    }

    private static NodeAction produce(String name, String content, String inputName) {
        return context -> {
            if (inputName == null) {
                return List.of(ProducedArtifact.of(name, content));
            }
            return List.of(ProducedArtifact.of(name, content, context.artifacts().latest(inputName).orElseThrow().ref()));
        };
    }

    /** Succeeds, except the first time it is called: then it signals it has started and never finishes in time. */
    private NodeAction diesOnFirstCall(AtomicInteger calls, String name, String inputName) {
        return context -> {
            if (calls.incrementAndGet() == 1) {
                reached.countDown();
                release.await();
                throw new IllegalStateException("the process died here");
            }
            return produce(name, name + "-content", inputName).execute(context);
        };
    }

    private static NodeAction counting(AtomicInteger calls, String name, String inputName) {
        return context -> {
            calls.incrementAndGet();
            return produce(name, name + "-content", inputName).execute(context);
        };
    }

    private Workflow chainWorkflow(AtomicInteger aCalls, AtomicInteger bCalls, AtomicInteger cCalls,
                                   java.util.function.UnaryOperator<NodeBinding.Builder> tweakB) {
        NodeBinding a = NodeBinding.builder("a", counting(aCalls, "a-out", null)).build();
        NodeBinding b = tweakB.apply(NodeBinding.builder("b", diesOnFirstCall(bCalls, "b-out", "a-out"))).build();
        NodeBinding c = NodeBinding.builder("c", counting(cCalls, "c-out", "b-out")).build();
        return new Workflow(chain("a", "b", "c"), List.of(a, b, c));
    }

    private static void waitFor(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(5);
        }
    }

    private void startReviewer() {
        reviewing = true;
        Thread.ofVirtual().start(() -> {
            while (reviewing) {
                ApprovalBroker approvals = liveApprovals;
                if (approvals != null) {
                    for (ApprovalRequest request : approvals.pending(RUN)) {
                        try {
                            approvals.approve(RUN, request.nodeId(), "reviewer", "ok");
                        } catch (IllegalStateException alreadyDecided) {
                            // withdrawn between listing and deciding
                        }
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

    /** What the next process finds on disk after the first dies: a frozen copy of the journal and the audit file. */
    private record Wreckage(RunSnapshot snapshot, Path auditCopy) { }

    private Wreckage crash(Process first, InMemoryRunJournal journal, CompletableFuture<RunReport> running) throws Exception {
        RunSnapshot snapshot = journal.load(RUN);
        Path copy = dir.resolve("audit-after-crash.jsonl");
        Files.copy(dir.resolve("audit-1.jsonl"), copy);
        // Only now let the dying engine wind down, so none of that reaches the frozen copies.
        first.engine.stop("test cleanup", "test");
        release.countDown();
        running.get(20, TimeUnit.SECONDS);
        return new Wreckage(snapshot, copy);
    }

    private InMemoryRunJournal freshJournalFrom(RunSnapshot snapshot) {
        InMemoryRunJournal journal = new InMemoryRunJournal();
        journal.register(snapshot.run());
        snapshot.nodes().forEach(node -> journal.nodeState(RUN, node));
        snapshot.artifacts().forEach(version -> journal.artifact(RUN, version));
        return journal;
    }

    private Process secondProcess(Wreckage wreckage, InMemoryRunJournal journal, Workflow workflow) {
        Process second = new Process(wreckage.auditCopy(), journal, workflow);
        second.memory.restore(wreckage.snapshot().artifacts());
        return second;
    }

    private InMemoryRunJournal newJournal() {
        InMemoryRunJournal journal = new InMemoryRunJournal();
        journal.register(RunRecord.started(RUN, "test", "", "tester", CLOCK.instant(), dir.toString()));
        return journal;
    }

    // ------------------------------------------------------------ tests

    @Test
    void aCrashedRunContinuesFromTheLastFinishedNodeAndNeverRepeatsFinishedWork() throws Exception {
        AtomicInteger a = new AtomicInteger();
        AtomicInteger b = new AtomicInteger();
        AtomicInteger c = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process first = new Process(dir.resolve("audit-1.jsonl"), journal, chainWorkflow(a, b, c, builder -> builder));
        CompletableFuture<RunReport> running = CompletableFuture.supplyAsync(first.engine::execute);
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        Wreckage wreckage = crash(first, journal, running);

        assertThat(wreckage.snapshot().states()).containsEntry(NodeId.of("a"), NodeState.SUCCEEDED)
                .containsEntry(NodeId.of("b"), NodeState.RUNNING);

        InMemoryRunJournal journal2 = freshJournalFrom(wreckage.snapshot());
        Process second = secondProcess(wreckage, journal2, chainWorkflow(a, b, c, builder -> builder));
        ResumeSummary summary = second.engine.resume(wreckage.snapshot().states());
        RunReport report = second.engine.execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(summary.kept()).containsExactly(NodeId.of("a"));
        assertThat(summary.rerun()).containsExactly(NodeId.of("b"));
        assertThat(a.get()).as("finished work is not repeated").isEqualTo(1);
        assertThat(b.get()).as("the interrupted node ran again").isEqualTo(2);
        assertThat(c.get()).isEqualTo(1);
        assertThat(second.memory.history("a-out")).as("no duplicate version of a kept artifact").hasSize(1);
        assertThat(second.memory.latest("c-out").orElseThrow().inputs())
                .as("lineage is unbroken across the restart")
                .containsExactly(second.memory.latest("b-out").orElseThrow().ref());
        assertThat(journal2.load(RUN).states()).containsEntry(NodeId.of("c"), NodeState.SUCCEEDED);
    }

    @Test
    void resumingIsRecordedInTheAuditLogAndTheChainStaysValid() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process first = new Process(dir.resolve("audit-1.jsonl"), journal,
                chainWorkflow(counter, new AtomicInteger(), counter, builder -> builder));
        CompletableFuture<RunReport> running = CompletableFuture.supplyAsync(first.engine::execute);
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        Wreckage wreckage = crash(first, journal, running);

        Process second = secondProcess(wreckage, freshJournalFrom(wreckage.snapshot()),
                chainWorkflow(counter, new AtomicInteger(5), counter, builder -> builder));
        second.engine.resume(wreckage.snapshot().states());
        second.engine.execute();

        List<String> types = second.types();
        assertThat(types.stream().filter("RUN_STARTED"::equals).count()).as("the run is not started twice").isEqualTo(1);
        assertThat(types).contains("RUN_RESUMED");
        assertThat(types.indexOf("RUN_RESUMED")).isLessThan(types.lastIndexOf("RUN_FINISHED"));
        assertThat(second.audit.verify().valid()).isTrue();
    }

    @Test
    void anInterruptedNodeThatMayHaveChangedTheWorkspaceIsNotResumedAutomatically() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process first = new Process(dir.resolve("audit-1.jsonl"), journal,
                chainWorkflow(counter, new AtomicInteger(), counter, builder -> builder.rollback(context -> { })));
        CompletableFuture<RunReport> running = CompletableFuture.supplyAsync(first.engine::execute);
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        Wreckage wreckage = crash(first, journal, running);

        Process second = secondProcess(wreckage, freshJournalFrom(wreckage.snapshot()),
                chainWorkflow(counter, new AtomicInteger(5), counter, builder -> builder.rollback(context -> { })));
        assertThatThrownBy(() -> second.engine.resume(wreckage.snapshot().states()))
                .isInstanceOf(ResumeRefusedException.class)
                .hasMessageContaining("[b]")
                .hasMessageContaining("Start a new run");
        assertThat(second.types()).as("a refusal writes nothing").doesNotContain("RUN_RESUMED");
    }

    @Test
    void aNodeWithARollbackThatIsMarkedSafeToRerunIsResumed() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process first = new Process(dir.resolve("audit-1.jsonl"), journal,
                chainWorkflow(counter, new AtomicInteger(), counter, builder -> builder.rollback(context -> { }).safeToRerun()));
        CompletableFuture<RunReport> running = CompletableFuture.supplyAsync(first.engine::execute);
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        Wreckage wreckage = crash(first, journal, running);

        Process second = secondProcess(wreckage, freshJournalFrom(wreckage.snapshot()),
                chainWorkflow(counter, new AtomicInteger(5), counter,
                        builder -> builder.rollback(context -> { }).safeToRerun()));
        second.engine.resume(wreckage.snapshot().states());

        assertThat(second.engine.execute().status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void aRunCanOnlyBeResumedOnceAndOnlyBeforeItStarts() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process process = new Process(dir.resolve("audit-1.jsonl"), journal,
                chainWorkflow(counter, new AtomicInteger(5), counter, builder -> builder));

        process.engine.resume(Map.of());
        assertThatThrownBy(() -> process.engine.resume(Map.of())).isInstanceOf(IllegalStateException.class);

        Process started = new Process(dir.resolve("audit-2.jsonl"), newJournal(),
                chainWorkflow(counter, new AtomicInteger(5), counter, builder -> builder));
        started.engine.execute();
        assertThatThrownBy(() -> started.engine.resume(Map.of())).isInstanceOf(IllegalStateException.class);
    }

    // ------------------------------------------------------------ plan growth

    private static final class Extra {
        static NodeBinding planNode(NodeAction action) {
            return NodeBinding.builder("plan", action).planner(context -> {
                boolean wantsMore = context.outputs().stream().anyMatch(o -> o.content().equals("grow"));
                if (!wantsMore) {
                    return null;
                }
                NodeSpec spec = new NodeSpec(NodeId.of("extra"), "added at run time", Set.of(NodeId.of("plan")), false);
                NodeBinding binding = NodeBinding.builder("extra", extraAction).build();
                return new PlanExtension("plan asked for more work", List.of(spec), List.of(binding));
            }).build();
        }

        static volatile NodeAction extraAction;
    }

    private Workflow growingWorkflow(AtomicInteger extraCalls) {
        Extra.extraAction = diesOnFirstCall(extraCalls, "extra-out", "proposal");
        NodeBinding plan = Extra.planNode(produce("proposal", "grow", null));
        return new Workflow(WorkflowGraph.builder().node("plan", "plan", false).build(), List.of(plan));
    }

    @Test
    void planGrowthThatPeopleApprovedIsReplayedAndMustMatchTheAuditLog() throws Exception {
        AtomicInteger extraCalls = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process first = new Process(dir.resolve("audit-1.jsonl"), journal, growingWorkflow(extraCalls));
        startReviewer();
        CompletableFuture<RunReport> running = CompletableFuture.supplyAsync(first.engine::execute);
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        Wreckage wreckage = crash(first, journal, running);
        assertThat(wreckage.snapshot().states()).containsEntry(NodeId.of("extra"), NodeState.RUNNING);

        Process second = secondProcess(wreckage, freshJournalFrom(wreckage.snapshot()), growingWorkflow(extraCalls));
        ResumeSummary summary = second.engine.resume(wreckage.snapshot().states());
        RunReport report = second.engine.execute();

        assertThat(summary.planReplayed()).containsExactly(NodeId.of("extra"));
        assertThat(summary.kept()).containsExactly(NodeId.of("plan"));
        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).containsEntry(NodeId.of("extra"), NodeState.SUCCEEDED);
        assertThat(second.types().stream().filter("PLAN_EXTENDED"::equals).count())
                .as("the extension is replayed, not approved a second time").isEqualTo(1);
    }

    @Test
    void aPlanThatCannotBeReproducedFromTheAuditLogIsNotResumed() throws Exception {
        AtomicInteger extraCalls = new AtomicInteger();
        InMemoryRunJournal journal = newJournal();
        Process first = new Process(dir.resolve("audit-1.jsonl"), journal, growingWorkflow(extraCalls));
        startReviewer();
        CompletableFuture<RunReport> running = CompletableFuture.supplyAsync(first.engine::execute);
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        Wreckage wreckage = crash(first, journal, running);

        // The journal claims "plan" succeeded and the artifacts lead to an extension, but this audit log never approved one.
        Wreckage withoutLineage = new Wreckage(wreckage.snapshot(), dir.resolve("empty-audit.jsonl"));
        Process second = secondProcess(withoutLineage, freshJournalFrom(wreckage.snapshot()), growingWorkflow(extraCalls));

        assertThatThrownBy(() -> second.engine.resume(wreckage.snapshot().states()))
                .isInstanceOf(ResumeRefusedException.class)
                .hasMessageContaining("no approved extension");
    }

    @Test
    void theJournalCannotBeAheadOfTheArtifactsItRestores() throws IOException {
        InMemoryRunJournal journal = newJournal();
        InMemoryArtifactStore store = new InMemoryArtifactStore(CLOCK);
        JournalingArtifactStore journaling = new JournalingArtifactStore(store, journal, RUN);
        journaling.put("spec", "v1", "agent", NodeId.of("a"), List.of(), "first");
        journaling.put("spec", "v1", "agent", NodeId.of("a"), List.of(), "same content, nothing new");
        journaling.put("spec", "v2", "agent", NodeId.of("a"), List.of(), "revised");

        assertThat(journal.load(RUN).artifacts()).extracting(v -> v.name() + "@" + v.version())
                .containsExactly("spec@1", "spec@2");
    }
}
