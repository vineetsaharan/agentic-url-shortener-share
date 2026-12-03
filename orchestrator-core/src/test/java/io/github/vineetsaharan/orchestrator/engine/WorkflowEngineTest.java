package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.AuditLog;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.ChainVerification;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static io.github.vineetsaharan.orchestrator.run.NodeState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkflowEngineTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);
    private static final EngineConfig CONFIG = new EngineConfig(100, Duration.ofSeconds(20));

    @TempDir
    Path dir;

    private FileAuditLog audit;
    private InMemoryArtifactStore store;
    private ApprovalBroker broker;
    private final List<Duration> sleeps = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        audit = new FileAuditLog(dir.resolve("audit.jsonl"), CLOCK);
        store = new InMemoryArtifactStore(CLOCK);
        broker = new ApprovalBroker(CLOCK);
    }

    // ------------------------------------------------------------ helpers

    private static NodeId id(String value) {
        return NodeId.of(value);
    }

    private WorkflowEngine engine(EngineConfig config, WorkflowGraph graph, NodeBinding... bindings) {
        return new WorkflowEngine("run-1", new Workflow(graph, List.of(bindings)), store, audit, broker, config,
                CLOCK, sleeps::add);
    }

    private WorkflowEngine engine(WorkflowGraph graph, NodeBinding... bindings) {
        return engine(CONFIG, graph, bindings);
    }

    private static NodeAction produce(String name, String content, ArtifactRef... inputs) {
        return context -> List.of(ProducedArtifact.of(name, content, inputs));
    }

    private static NodeBinding node(String id, NodeAction action) {
        return NodeBinding.builder(id, action).build();
    }

    private static NodeAction alwaysFails() {
        return context -> {
            throw new IllegalStateException("agent crashed");
        };
    }

    private List<String> auditTypes() {
        return audit.records().stream().map(AuditRecord::type).toList();
    }

    private long count(String type) {
        return auditTypes().stream().filter(type::equals).count();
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

    private static CompletableFuture<RunReport> start(WorkflowEngine engine) {
        return CompletableFuture.supplyAsync(engine::execute);
    }

    private static RunReport await(CompletableFuture<RunReport> future) throws Exception {
        return future.get(20, TimeUnit.SECONDS);
    }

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

    // ------------------------------------------------------------ happy path and parallelism

    @Test
    void linearWorkflowRunsToCompletionAndRecordsLineage() {
        WorkflowEngine engine = engine(chain("a", "b", "c"),
                node("a", produce("a-out", "A")),
                node("b", produce("b-out", "B", new ArtifactRef("a-out", 1))),
                node("c", produce("c-out", "C", new ArtifactRef("b-out", 1))));

        RunReport report = engine.execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates().values()).containsOnly(SUCCEEDED);
        assertThat(store.lineage(new ArtifactRef("c-out", 1))).extracting(ArtifactVersion::name)
                .containsExactly("b-out", "a-out");
        assertThat(store.get(new ArtifactRef("b-out", 1)).producedBy()).isEqualTo("b-agent");
        assertThat(auditTypes()).first().isEqualTo("RUN_STARTED");
        assertThat(auditTypes()).last().isEqualTo("RUN_FINISHED");
        assertThat(audit.verify().valid()).isTrue();
    }

    @Test
    void independentBranchesRunAtTheSameTimeAndTheJoinWaitsForBoth() {
        CountDownLatch bothRunning = new CountDownLatch(2);
        ConcurrentLinkedQueue<String> order = new ConcurrentLinkedQueue<>();
        NodeAction branch = context -> {
            bothRunning.countDown();
            if (!bothRunning.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("branches did not overlap, so they did not run in parallel");
            }
            order.add(context.nodeId().value());
            return List.of();
        };
        WorkflowGraph graph = WorkflowGraph.builder()
                .node("root", "root", false)
                .node("x", "x", false, "root")
                .node("y", "y", false, "root")
                .node("join", "join", false, "x", "y")
                .build();

        RunReport report = engine(graph,
                node("root", context -> List.of()),
                node("x", branch),
                node("y", branch),
                node("join", context -> {
                    order.add("join");
                    return List.of();
                })).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(order).hasSize(3);
        assertThat(order.stream().toList().get(2)).isEqualTo("join");
    }

    // ------------------------------------------------------------ retries, fallback, rollback

    @Test
    void failedAttemptsAreRetriedWithExponentialBackoff() {
        AtomicInteger calls = new AtomicInteger();
        NodeAction flaky = context -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("transient");
            }
            return List.of(ProducedArtifact.of("out", "ok"));
        };

        RunReport report = engine(chain("a"), NodeBinding.builder("a", flaky)
                .retry(RetryPolicy.exponential(3, Duration.ofMillis(100))).build()).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(calls).hasValue(3);
        assertThat(sleeps).containsExactly(Duration.ofMillis(100), Duration.ofMillis(200));
        assertThat(count("ATTEMPT_FAILED")).isEqualTo(2);
        assertThat(count("ATTEMPT_STARTED")).isEqualTo(3);
    }

    @Test
    void fallbackRunsOnceAfterPrimaryAttemptsAreExhausted() {
        AtomicInteger primaryCalls = new AtomicInteger();
        NodeAction primary = context -> {
            primaryCalls.incrementAndGet();
            throw new IllegalStateException("model unavailable");
        };
        AtomicReference<NodeContext> fallbackContext = new AtomicReference<>();
        NodeAction fallback = context -> {
            fallbackContext.set(context);
            return List.of(ProducedArtifact.of("out", "template output"));
        };

        RunReport report = engine(chain("a"), NodeBinding.builder("a", primary)
                .retry(RetryPolicy.exponential(2, Duration.ofMillis(50)))
                .fallback(fallback).build()).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(primaryCalls).hasValue(2);
        assertThat(fallbackContext.get().isFallback()).isTrue();
        assertThat(fallbackContext.get().attempt()).isEqualTo(3);
        assertThat(sleeps).containsExactly(Duration.ofMillis(50));
        assertThat(count("FALLBACK_USED")).isEqualTo(1);
        assertThat(store.latest("out").orElseThrow().content()).isEqualTo("template output");
    }

    @Test
    void nodeThatFailsForGoodIsRolledBackAndTheRunHaltsWhileSiblingsFinish() {
        AtomicInteger rollbacks = new AtomicInteger();
        WorkflowGraph graph = WorkflowGraph.builder()
                .node("a", "fails", false)
                .node("b", "after a", false, "a")
                .node("s", "independent sibling", false)
                .build();

        RunReport report = engine(graph,
                NodeBinding.builder("a", alwaysFails())
                        .retry(RetryPolicy.exponential(2, Duration.ofMillis(10)))
                        .rollback(context -> rollbacks.incrementAndGet()).build(),
                node("b", produce("b-out", "B")),
                node("s", produce("s-out", "S"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("node a failed").contains("agent crashed");
        assertThat(report.nodeStates()).containsEntry(id("a"), ROLLED_BACK)
                .containsEntry(id("b"), CANCELLED)
                .containsEntry(id("s"), SUCCEEDED);
        assertThat(rollbacks).hasValue(1);
        assertThat(store.latest("b-out")).isEmpty();
        assertThat(auditTypes()).contains("ROLLBACK_PERFORMED", "RUN_HALTED");
    }

    @Test
    void failureWithoutRollbackStaysFailedAndIsRecorded() {
        RunReport report = engine(chain("a", "b"), node("a", alwaysFails()), node("b", produce("b", "B"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.nodeStates()).containsEntry(id("a"), FAILED).containsEntry(id("b"), CANCELLED);
        assertThat(auditTypes()).contains("NO_ROLLBACK_DEFINED");
    }

    @Test
    void failingRollbackSafeStopsTheRun() {
        RunReport report = engine(chain("a", "b"),
                NodeBinding.builder("a", alwaysFails()).rollback(context -> {
                    throw new IllegalStateException("snapshot missing");
                }).build(),
                node("b", produce("b", "B"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("rollback of a failed").contains("snapshot missing");
        assertThat(auditTypes()).contains("ROLLBACK_FAILED", "SAFE_STOP");
    }

    // ------------------------------------------------------------ gates

    @Test
    void failedExitGateTriggersRetryAndTheAgentSeesTheFeedback() {
        AtomicReference<List<String>> feedbackOnRetry = new AtomicReference<>();
        NodeAction agent = context -> {
            if (context.attempt() == 1) {
                return List.of(ProducedArtifact.of("code", "code without tests"));
            }
            feedbackOnRetry.set(context.feedback());
            return List.of(ProducedArtifact.of("code", "code with tests"));
        };
        Gate hasTests = Gate.of("has-tests", context -> context.outputs().stream()
                .allMatch(o -> o.content().contains("with tests")) ? GateResult.pass() : GateResult.fail("no tests"));

        RunReport report = engine(chain("a"), NodeBinding.builder("a", agent)
                .retry(RetryPolicy.exponential(2, Duration.ZERO)).exitGate(hasTests).build()).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(feedbackOnRetry.get()).hasSize(1);
        assertThat(feedbackOnRetry.get().get(0)).contains("exit gate 'has-tests' failed").contains("no tests");
        assertThat(store.history("code")).hasSize(1);
        assertThat(store.latest("code").orElseThrow().content()).isEqualTo("code with tests");
        assertThat(count("GATE_FAILED")).isEqualTo(1);
    }

    @Test
    void failedEntryGateMeansTheAgentNeverRunsAndTheNodeFailsWithoutRetry() {
        AtomicInteger calls = new AtomicInteger();
        Gate approvedDesign = Gate.of("design-present", context -> GateResult.fail("design is missing"));

        RunReport report = engine(chain("a", "b"),
                NodeBinding.builder("a", context -> {
                    calls.incrementAndGet();
                    return List.of();
                }).retry(RetryPolicy.exponential(3, Duration.ZERO)).entryGate(approvedDesign).build(),
                node("b", produce("b", "B"))).execute();

        assertThat(calls).hasValue(0);
        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("entry gate 'design-present' failed").contains("design is missing");
        assertThat(report.nodeStates()).containsEntry(id("a"), FAILED).containsEntry(id("b"), CANCELLED);
    }

    @Test
    void criticalGateFailureSafeStopsImmediatelyWithoutRetries() {
        AtomicInteger calls = new AtomicInteger();
        Gate noSecrets = Gate.of("no-secrets", context -> context.outputs().stream()
                .anyMatch(o -> o.content().contains("API_KEY=")) ? GateResult.critical("secret in output") : GateResult.pass());

        RunReport report = engine(chain("a", "b"),
                NodeBinding.builder("a", context -> {
                    calls.incrementAndGet();
                    return List.of(ProducedArtifact.of("cfg", "API_KEY=abc"));
                }).retry(RetryPolicy.exponential(3, Duration.ZERO)).exitGate(noSecrets).build(),
                node("b", produce("b", "B"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("no-secrets").contains("secret in output");
        assertThat(calls).hasValue(1);
        assertThat(store.latest("cfg")).isEmpty();
        assertThat(report.nodeStates()).containsEntry(id("a"), CANCELLED).containsEntry(id("b"), CANCELLED);
        assertThat(auditTypes()).contains("GATE_FAILED", "SAFE_STOP");
    }

    @Test
    void outputCitingAnUnknownInputIsRejectedAsAFailedAttempt() {
        RunReport report = engine(chain("a"),
                node("a", produce("out", "x", new ArtifactRef("ghost", 1)))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("unknown input ghost@1");
        assertThat(store.latest("out")).isEmpty();
    }

    // ------------------------------------------------------------ human approval

    private static WorkflowGraph highImpactThenNext() {
        return WorkflowGraph.builder()
                .node("design", "design", true)
                .node("build", "build", false, "design")
                .build();
    }

    @Test
    void highImpactNodeWaitsForAHumanAndStoresNothingUntilApproved() throws Exception {
        WorkflowEngine engine = engine(highImpactThenNext(),
                node("design", produce("design-doc", "the design")),
                node("build", produce("code", "the code", new ArtifactRef("design-doc", 1))));

        CompletableFuture<RunReport> future = start(engine);
        waitFor("approval request", () -> !broker.pending().isEmpty());

        ApprovalRequest request = broker.pending("run-1").get(0);
        assertThat(request.nodeId()).isEqualTo(id("design"));
        assertThat(request.proposed()).extracting(ProducedArtifact::content).containsExactly("the design");
        assertThat(engine.run().stateOf(id("design"))).isEqualTo(AWAITING_APPROVAL);
        assertThat(engine.run().stateOf(id("build"))).isEqualTo(PENDING);
        assertThat(store.latest("design-doc")).isEmpty();
        assertThat(future).isNotDone();

        broker.approve("run-1", id("design"), "alice", "looks good");
        RunReport report = await(future);

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(store.latest("design-doc")).isPresent();
        AuditRecord granted = audit.records().stream()
                .filter(r -> r.type().equals("APPROVAL_GRANTED")).findFirst().orElseThrow();
        assertThat(granted.actor()).isEqualTo("alice");
        assertThat(granted.data()).containsEntry("comment", "looks good");
    }

    @Test
    void rejectionFeedsTheCommentBackToTheAgentWhichRevisesAndIsApproved() throws Exception {
        AtomicReference<List<String>> feedbackSeen = new AtomicReference<>();
        NodeAction agent = context -> {
            if (context.attempt() == 1) {
                return List.of(ProducedArtifact.of("design-doc", "design v1"));
            }
            feedbackSeen.set(context.feedback());
            return List.of(ProducedArtifact.of("design-doc", "design v2 with rate limiting"));
        };
        WorkflowEngine engine = engine(highImpactThenNext(),
                NodeBinding.builder("design", agent).retry(RetryPolicy.exponential(2, Duration.ZERO)).build(),
                node("build", produce("code", "code")));

        CompletableFuture<RunReport> future = start(engine);
        waitFor("first approval request", () -> !broker.pending().isEmpty());
        broker.reject("run-1", id("design"), "bob", "add rate limiting");
        waitFor("second approval request", () -> !broker.pending().isEmpty());
        broker.approve("run-1", id("design"), "bob", "better");
        RunReport report = await(future);

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(feedbackSeen.get()).singleElement().asString()
                .contains("rejected by bob").contains("add rate limiting");
        assertThat(store.history("design-doc")).hasSize(1);
        assertThat(store.latest("design-doc").orElseThrow().content()).isEqualTo("design v2 with rate limiting");
        assertThat(count("APPROVAL_REJECTED")).isEqualTo(1);
        assertThat(count("APPROVAL_GRANTED")).isEqualTo(1);
    }

    @Test
    void rejectionWithNoAttemptsLeftRollsTheNodeBack() throws Exception {
        AtomicInteger rollbacks = new AtomicInteger();
        WorkflowEngine engine = engine(highImpactThenNext(),
                NodeBinding.builder("design", produce("design-doc", "design"))
                        .rollback(context -> rollbacks.incrementAndGet()).build(),
                node("build", produce("code", "code")));

        CompletableFuture<RunReport> future = start(engine);
        waitFor("approval request", () -> !broker.pending().isEmpty());
        broker.reject("run-1", id("design"), "carol", "not acceptable");
        RunReport report = await(future);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.nodeStates()).containsEntry(id("design"), ROLLED_BACK).containsEntry(id("build"), CANCELLED);
        assertThat(rollbacks).hasValue(1);
        assertThat(store.latest("design-doc")).isEmpty();
    }

    @Test
    void unansweredApprovalSafeStopsInsteadOfApprovingByDefault() throws Exception {
        EngineConfig quick = new EngineConfig(100, Duration.ofMillis(200));

        RunReport report = engine(quick, highImpactThenNext(),
                node("design", produce("design-doc", "design")),
                node("build", produce("code", "code"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("timed out");
        assertThat(broker.pending()).isEmpty();
        assertThat(store.latest("design-doc")).isEmpty();
        assertThat(report.nodeStates()).containsEntry(id("design"), CANCELLED).containsEntry(id("build"), CANCELLED);
    }

    @Test
    void graphIndependentRequireApprovalFlagAlsoForcesAnApproval() throws Exception {
        WorkflowEngine engine = engine(chain("a"),
                NodeBinding.builder("a", produce("out", "x")).requireApproval().build());

        CompletableFuture<RunReport> future = start(engine);
        waitFor("approval request", () -> !broker.pending().isEmpty());
        broker.approve("run-1", id("a"), "dana", "");

        assertThat(await(future).status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    // ------------------------------------------------------------ safe-stop, budget, re-plan

    @Test
    void operatorSafeStopReleasesAWaitingApprovalAndCancelsUnfinishedWork() throws Exception {
        WorkflowEngine engine = engine(highImpactThenNext(),
                node("design", produce("design-doc", "design")),
                node("build", produce("code", "code")));

        CompletableFuture<RunReport> future = start(engine);
        waitFor("approval request", () -> !broker.pending().isEmpty());
        engine.stop("kill switch pressed", "alice");
        RunReport report = await(future);

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).isEqualTo("kill switch pressed");
        assertThat(report.nodeStates()).containsEntry(id("design"), CANCELLED).containsEntry(id("build"), CANCELLED);
        assertThat(broker.pending()).isEmpty();
        AuditRecord stop = audit.records().stream().filter(r -> r.type().equals("SAFE_STOP")).findFirst().orElseThrow();
        assertThat(stop.actor()).isEqualTo("alice");
        assertThat(audit.verify().valid()).isTrue();
    }

    /**
     * The run's report must not be taken until a safe-stop has finished cancelling. A node that is running when the stop
     * begins notices the flag as soon as its action returns and unwinds, which ends the run; if the report were taken
     * then, while the stopping thread had not yet cancelled anything, it would show that node still RUNNING and the audit
     * log would record the cancellation after the run had finished. The stopping thread is held inside the SAFE_STOP
     * audit write, which happens after the flag is set and before anything is cancelled, so the order is forced rather
     * than left to timing.
     */
    @Test
    void theReportWaitsForASafeStopThatHasNotFinishedCancelling() throws Exception {
        CountDownLatch stopperHeld = new CountDownLatch(1);
        CountDownLatch releaseStopper = new CountDownLatch(1);
        AuditLog holdingTheStop = new AuditLog() {
            @Override
            public AuditRecord append(String runId, String type, String nodeId, String actor, Map<String, String> data) {
                if (type.equals("SAFE_STOP")) {
                    stopperHeld.countDown();
                    try {
                        assertThat(releaseStopper.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                return audit.append(runId, type, nodeId, actor, data);
            }

            @Override
            public List<AuditRecord> records() {
                return audit.records();
            }

            @Override
            public ChainVerification verify() {
                return audit.verify();
            }

            @Override
            public String headHash() {
                return audit.headHash();
            }
        };
        CountDownLatch actionStarted = new CountDownLatch(1);
        CountDownLatch finishAction = new CountDownLatch(1);
        NodeAction slow = context -> {
            actionStarted.countDown();
            assertThat(finishAction.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of(ProducedArtifact.of("out", "x"));
        };
        WorkflowEngine engine = new WorkflowEngine("run-1", new Workflow(chain("a"), List.of(node("a", slow))), store,
                holdingTheStop, broker, CONFIG, CLOCK, sleeps::add);

        CompletableFuture<RunReport> future = start(engine);
        assertThat(actionStarted.await(10, TimeUnit.SECONDS)).isTrue();
        Thread stopper = new Thread(() -> engine.stop("kill switch pressed", "alice"));
        stopper.start();
        assertThat(stopperHeld.await(10, TimeUnit.SECONDS)).isTrue(); // the flag is set; nothing has been cancelled
        finishAction.countDown();                                     // the node returns, sees the flag and unwinds

        assertThatThrownBy(() -> future.get(300, TimeUnit.MILLISECONDS))
                .as("the report must wait for the stop to finish").isInstanceOf(TimeoutException.class);

        releaseStopper.countDown();
        RunReport report = await(future);
        stopper.join(10_000);

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.nodeStates()).containsEntry(id("a"), CANCELLED);
        List<AuditRecord> records = audit.records();
        int stopAt = indexOf(records, r -> r.type().equals("SAFE_STOP"));
        int cancelledAt = indexOf(records, r -> r.type().equals("NODE_TRANSITION") && "CANCELLED".equals(r.data().get("to")));
        int finishedAt = indexOf(records, r -> r.type().equals("RUN_FINISHED"));
        assertThat(stopAt).isGreaterThanOrEqualTo(0).isLessThan(cancelledAt);
        assertThat(cancelledAt).isLessThan(finishedAt);
        assertThat(audit.verify().valid()).isTrue();
    }

    private static int indexOf(List<AuditRecord> records, Predicate<AuditRecord> match) {
        for (int i = 0; i < records.size(); i++) {
            if (match.test(records.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * A stop that lands after the broker was cleared but before the node files its request used to leave that request
     * waiting for the whole approval timeout. The stop is triggered by the node's own move to "awaiting approval", which is
     * the exact moment between deciding to ask and asking.
     */
    @Test
    void aSafeStopThatLandsJustBeforeAnApprovalIsFiledIsStillHonouredAtOnce() {
        EngineConfig patient = new EngineConfig(200, Duration.ofSeconds(30));
        WorkflowEngine engine = engine(patient, chain("a"),
                NodeBinding.builder("a", produce("out", "x")).requireApproval().build());
        AtomicBoolean stopped = new AtomicBoolean();
        engine.run().addListener(event -> {
            if (event.to() == AWAITING_APPROVAL && stopped.compareAndSet(false, true)) {
                engine.stop("operator", "alice");
            }
        });

        long started = System.nanoTime();
        RunReport report = engine.execute();

        assertThat(Duration.ofNanos(System.nanoTime() - started)).as("did not wait for the approval timeout").isLessThan(Duration.ofSeconds(10));
        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).isEqualTo("operator");
        assertThat(broker.pending()).isEmpty();
        assertThat(store.latest("out")).isEmpty();
    }

    @Test
    void safeStopWhileAnAgentIsRunningDiscardsItsOutput() throws Exception {
        CountDownLatch agentRunning = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        NodeAction slow = context -> {
            agentRunning.countDown();
            release.await(10, TimeUnit.SECONDS);
            return List.of(ProducedArtifact.of("out", "late output"));
        };
        WorkflowEngine engine = engine(chain("a", "b"), node("a", slow), node("b", produce("b", "B")));

        CompletableFuture<RunReport> future = start(engine);
        assertThat(agentRunning.await(10, TimeUnit.SECONDS)).isTrue();
        engine.stop("operator", "alice");
        release.countDown();
        RunReport report = await(future);

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(store.latest("out")).isEmpty();
        assertThat(report.nodeStates().values()).containsOnly(CANCELLED);
    }

    @Test
    void exhaustedAttemptBudgetSafeStopsTheRun() {
        EngineConfig tiny = new EngineConfig(2, Duration.ofSeconds(5));

        RunReport report = engine(tiny, chain("a", "b", "c"),
                node("a", produce("a", "A")), node("b", produce("b", "B")), node("c", produce("c", "C"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("attempt budget of 2 exhausted");
        assertThat(report.nodeStates()).containsEntry(id("a"), SUCCEEDED).containsEntry(id("b"), SUCCEEDED)
                .containsEntry(id("c"), CANCELLED);
    }

    @Test
    void upstreamChangeMidRunInvalidatesDownstreamWorkAndReRunsIt() throws Exception {
        AtomicInteger aRuns = new AtomicInteger();
        AtomicInteger bRuns = new AtomicInteger();
        AtomicInteger cRuns = new AtomicInteger();
        AtomicInteger dRuns = new AtomicInteger();
        CountDownLatch dRunning = new CountDownLatch(1);
        CountDownLatch releaseD = new CountDownLatch(1);
        NodeAction d = context -> {
            if (dRuns.incrementAndGet() == 1) {
                dRunning.countDown();
                releaseD.await(10, TimeUnit.SECONDS);
            }
            return List.of(ProducedArtifact.of("d-out", "D"));
        };
        WorkflowEngine engine = engine(chain("a", "b", "c", "d"),
                node("a", context -> {
                    aRuns.incrementAndGet();
                    return List.of(ProducedArtifact.of("a-out", "A"));
                }),
                node("b", context -> {
                    bRuns.incrementAndGet();
                    return List.of(ProducedArtifact.of("b-out", "B", new ArtifactRef("a-out", 1)));
                }),
                node("c", context -> {
                    cRuns.incrementAndGet();
                    return List.of(ProducedArtifact.of("c-out", "C", new ArtifactRef("b-out", 1)));
                }),
                node("d", d));

        CompletableFuture<RunReport> future = start(engine);
        assertThat(dRunning.await(10, TimeUnit.SECONDS)).isTrue();
        var invalidated = engine.outputChanged(id("a"), "requirements changed");
        releaseD.countDown();
        RunReport report = await(future);

        assertThat(invalidated).containsExactlyInAnyOrder(id("b"), id("c"), id("d"));
        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(aRuns).hasValue(1);
        assertThat(bRuns).hasValue(2);
        assertThat(cRuns).hasValue(2);
        assertThat(dRuns).hasValue(2);
        assertThat(count("REPLAN")).isEqualTo(1);
        assertThat(count("OUTPUT_DISCARDED")).isEqualTo(1);
        assertThat(store.history("b-out")).hasSize(1);
        assertThat(audit.verify().valid()).isTrue();
    }

    // ------------------------------------------------------------ supporting types

    @Test
    void runCanOnlyBeExecutedOnce() {
        WorkflowEngine engine = engine(chain("a"), node("a", produce("a", "A")));
        engine.execute();

        org.assertj.core.api.Assertions.assertThatThrownBy(engine::execute)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void workflowRejectsMissingOrUnknownBindings() {
        WorkflowGraph graph = chain("a", "b");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new Workflow(graph, List.of(node("a", produce("a", "A")))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("No binding for node b");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new Workflow(graph, List.of(node("a", produce("a", "A")), node("b", produce("b", "B")),
                                node("zzz", produce("z", "Z")))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown node zzz");
    }

    @Test
    void retryPolicyBackoffGrowsAndIsCapped() {
        RetryPolicy policy = new RetryPolicy(10, Duration.ofSeconds(1), 2.0, Duration.ofSeconds(5));

        assertThat(policy.backoffAfter(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.backoffAfter(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.backoffAfter(3)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.backoffAfter(4)).isEqualTo(Duration.ofSeconds(5));
        assertThat(policy.backoffAfter(9)).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void invalidRetryAndEngineSettingsAreRejected() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> RetryPolicy.exponential(0, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new EngineConfig(0, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new EngineConfig(1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void brokerRejectsDecisionsWithoutAPendingRequestOrAnApprover() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> broker.approve("run-1", id("a"), "alice", ""))
                .isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> broker.approve("run-1", id("a"), " ", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void brokerRefusesTwoPendingRequestsForTheSameNode() {
        ApprovalRequest request = new ApprovalRequest("run-1", id("a"), "agent", List.of(), CLOCK.instant());
        broker.request(request);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> broker.request(request))
                .isInstanceOf(IllegalStateException.class);
    }
}
