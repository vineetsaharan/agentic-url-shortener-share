package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static io.github.vineetsaharan.orchestrator.run.NodeState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Conditional nodes, questions to a person, and plan extension. */
class EngineAdaptivePlanTest {

    private static final String RUN = "run-adaptive";
    private static final Clock CLOCK = Clock.systemUTC();

    @TempDir
    Path dir;

    private FileAuditLog audit;
    private InMemoryArtifactStore store;
    private ApprovalBroker approvals;
    private ClarificationBroker clarifications;
    private volatile boolean reviewing;
    private final List<ApprovalRequest> seenRequests = new CopyOnWriteArrayList<>();
    private final List<String> rejectOnceNodes = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        audit = new FileAuditLog(dir.resolve("audit.jsonl"), CLOCK);
        store = new InMemoryArtifactStore(CLOCK);
        approvals = new ApprovalBroker(CLOCK);
        clarifications = new ClarificationBroker(CLOCK);
    }

    @AfterEach
    void tearDown() {
        reviewing = false;
    }

    // ------------------------------------------------------------ helpers

    private static NodeId id(String value) {
        return NodeId.of(value);
    }

    private WorkflowEngine engine(EngineConfig config, WorkflowGraph graph, NodeBinding... bindings) {
        return new WorkflowEngine(RUN, new Workflow(graph, List.of(bindings)), store, audit, approvals, clarifications,
                config, CLOCK, duration -> { });
    }

    private WorkflowEngine engine(WorkflowGraph graph, NodeBinding... bindings) {
        return engine(new EngineConfig(100, Duration.ofSeconds(20)), graph, bindings);
    }

    private static NodeBinding node(String id, NodeAction action) {
        return NodeBinding.builder(id, action).build();
    }

    private static NodeAction makes(String name, String content) {
        return context -> List.of(ProducedArtifact.of(name, content));
    }

    private List<String> types() {
        return audit.records().stream().map(AuditRecord::type).toList();
    }

    private AuditRecord first(String type) {
        return audit.records().stream().filter(r -> r.type().equals(type)).findFirst().orElseThrow();
    }

    /** Stand-in for a human reviewer: records each request, then approves it (or rejects the listed nodes once). */
    private void startReviewer() {
        reviewing = true;
        Thread.ofVirtual().start(() -> {
            while (reviewing) {
                for (ApprovalRequest request : approvals.pending(RUN)) {
                    try {
                        seenRequests.add(request);
                        if (rejectOnceNodes.remove(request.nodeId().value())) {
                            approvals.reject(RUN, request.nodeId(), "reviewer", "not that plan");
                        } else {
                            approvals.approve(RUN, request.nodeId(), "reviewer", "ok");
                        }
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

    private static NodeSpec spec(String id, String... dependsOn) {
        return spec(id, false, dependsOn);
    }

    private static NodeSpec spec(String id, boolean highImpact, String... dependsOn) {
        return new NodeSpec(id(id), "added " + id, Set.of(java.util.Arrays.stream(dependsOn).map(NodeId::of).toArray(NodeId[]::new)), highImpact);
    }

    // ------------------------------------------------------------ conditional nodes

    @Test
    void aNodeWhoseSkipConditionHoldsIsSkippedAndItsDependentsStillRun() {
        AtomicInteger clarifyRuns = new AtomicInteger();
        WorkflowGraph graph = chain("assess", "clarify", "build");

        RunReport report = engine(graph,
                node("assess", makes("score", "5")),
                NodeBinding.builder("clarify", context -> {
                    clarifyRuns.incrementAndGet();
                    return List.of();
                }).skipWhen(context -> Integer.parseInt(context.artifacts().latest("score").orElseThrow().content()) < 50,
                        "request is already clear").build(),
                node("build", makes("done", "yes"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).containsEntry(id("clarify"), SKIPPED).containsEntry(id("build"), SUCCEEDED);
        assertThat(clarifyRuns).hasValue(0);
        assertThat(first("NODE_SKIPPED").data()).containsEntry("reason", "request is already clear");
        assertThat(report.nodeStates().values()).noneMatch(state -> state == FAILED);
    }

    @Test
    void aNodeWhoseSkipConditionDoesNotHoldRunsNormally() {
        AtomicInteger clarifyRuns = new AtomicInteger();

        RunReport report = engine(chain("assess", "clarify"),
                node("assess", makes("score", "80")),
                NodeBinding.builder("clarify", context -> {
                    clarifyRuns.incrementAndGet();
                    return List.of();
                }).skipWhen(context -> Integer.parseInt(context.artifacts().latest("score").orElseThrow().content()) < 50,
                        "clear").build()).execute();

        assertThat(report.nodeStates()).containsEntry(id("clarify"), SUCCEEDED);
        assertThat(clarifyRuns).hasValue(1);
        assertThat(types()).doesNotContain("NODE_SKIPPED");
    }

    // ------------------------------------------------------------ questions to a person

    private static final Question THREAT = Question.choice("threat", "Which threat matters most?", "Shapes the design",
            "account takeover", "credential stuffing", "weak passwords");

    private NodeAction asking() {
        return context -> {
            Map<String, String> answers = context.humanInput().ask(List.of(THREAT, Question.freeText("note", "Anything else?", "")));
            return List.of(ProducedArtifact.of("decision", answers.get("threat") + "|" + answers.get("note")));
        };
    }

    @Test
    void aNodeCanAskAPersonAndUseTheAnswers() throws Exception {
        WorkflowEngine engine = engine(chain("clarify", "act"), node("clarify", asking()), node("act", makes("done", "y")));

        CompletableFuture<RunReport> future = CompletableFuture.supplyAsync(engine::execute);
        waitFor("questions", () -> !clarifications.pending(RUN).isEmpty());
        ClarificationRequest request = clarifications.pending(RUN).get(0);
        assertThat(request.questions()).extracting(Question::id).containsExactly("threat", "note");
        assertThat(engine.run().stateOf(id("act"))).isEqualTo(PENDING);

        clarifications.answer(RUN, id("clarify"), "alice", Map.of("threat", "account takeover", "note", "mobile app too"));
        RunReport report = future.get(20, TimeUnit.SECONDS);

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(store.latest("decision").orElseThrow().content()).isEqualTo("account takeover|mobile app too");
        AuditRecord answered = first("CLARIFICATION_ANSWERED");
        assertThat(answered.actor()).isEqualTo("alice");
        assertThat(answered.data()).containsEntry("answer.threat", "account takeover").containsEntry("answered_by", "alice");
        assertThat(types()).contains("CLARIFICATION_REQUESTED");
    }

    @Test
    void invalidAnswersAreRefusedAndTheQuestionStaysOpen() throws Exception {
        WorkflowEngine engine = engine(chain("clarify"), node("clarify", asking()));
        CompletableFuture<RunReport> future = CompletableFuture.supplyAsync(engine::execute);
        waitFor("questions", () -> !clarifications.pending(RUN).isEmpty());

        assertThatThrownBy(() -> clarifications.answer(RUN, id("clarify"), "alice", Map.of("threat", "boredom", "note", "x")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must be one of");
        assertThatThrownBy(() -> clarifications.answer(RUN, id("clarify"), "alice", Map.of("threat", "account takeover")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'note' needs an answer");
        assertThatThrownBy(() -> clarifications.answer(RUN, id("clarify"), " ", Map.of("threat", "account takeover", "note", "x")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("named person");
        assertThatThrownBy(() -> clarifications.answer(RUN, id("clarify"), "alice",
                Map.of("threat", "account takeover", "note", "x".repeat(501))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("longer than");
        assertThat(clarifications.pending(RUN)).hasSize(1);

        clarifications.answer(RUN, id("clarify"), "alice", Map.of("threat", "weak passwords", "note", "ok"));
        assertThat(future.get(20, TimeUnit.SECONDS).status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void answeringWithNothingPendingIsAnError() {
        assertThatThrownBy(() -> clarifications.answer(RUN, id("ghost"), "alice", Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unansweredQuestionsSafeStopTheRunInsteadOfGuessing() {
        EngineConfig quick = new EngineConfig(100, Duration.ofMillis(200));

        RunReport report = engine(quick, chain("clarify", "act"), node("clarify", asking()), node("act", makes("done", "y"))).execute();

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(report.reason()).contains("went unanswered");
        assertThat(clarifications.pending(RUN)).isEmpty();
        assertThat(store.latest("decision")).isEmpty();
        assertThat(report.nodeStates().values()).containsOnly(CANCELLED);
    }

    @Test
    void aSafeStopReleasesAWaitingQuestion() throws Exception {
        WorkflowEngine engine = engine(chain("clarify", "act"), node("clarify", asking()), node("act", makes("done", "y")));
        CompletableFuture<RunReport> future = CompletableFuture.supplyAsync(engine::execute);
        waitFor("questions", () -> !clarifications.pending(RUN).isEmpty());

        engine.stop("operator", "alice");
        RunReport report = future.get(20, TimeUnit.SECONDS);

        assertThat(report.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(clarifications.pending(RUN)).isEmpty();
    }

    // ------------------------------------------------------------ plan extension

    /** b adds c (after b) and d (after c); the extension carries its own bindings. */
    private static Function<PlanContext, PlanExtension> addsCThenD(AtomicInteger plannerCalls) {
        return context -> {
            plannerCalls.incrementAndGet();
            return new PlanExtension("because of " + context.outputs().get(0).name(),
                    List.of(spec("c", "b"), spec("d", "c")),
                    List.of(node("c", makes("c-out", "C")), node("d", makes("d-out", "D"))));
        };
    }

    @Test
    void anAcceptedNodeCanGrowThePlanAndTheNewNodesRunAfterIt() {
        AtomicInteger calls = new AtomicInteger();
        startReviewer();

        WorkflowEngine engine = engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(addsCThenD(calls)).build());
        RunReport report = engine.execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).hasSize(4).containsEntry(id("c"), SUCCEEDED).containsEntry(id("d"), SUCCEEDED);
        assertThat(store.latest("d-out")).isPresent();
        assertThat(engine.run().graph().dependenciesOf(id("d"))).containsExactly(id("c"));
        AuditRecord extended = first("PLAN_EXTENDED");
        assertThat(extended.nodeId()).isEqualTo("b");
        assertThat(extended.data()).containsEntry("reason", "because of b-out").containsEntry("because_of", "b-out@1");
        assertThat(extended.data().get("added")).contains("c").contains("d");
        assertThat(types()).contains("PLAN_PROPOSED").containsSubsequence("PLAN_PROPOSED", "APPROVAL_GRANTED", "PLAN_EXTENDED");
        assertThat(audit.verify().valid()).isTrue();
    }

    @Test
    void growingThePlanAlwaysNeedsAHumanEvenWhenTheNodeItselfDoesNot() {
        startReviewer();

        engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(addsCThenD(new AtomicInteger())).build()).execute();

        assertThat(seenRequests).extracting(r -> r.nodeId().value()).containsExactly("b");
        ApprovalRequest request = seenRequests.get(0);
        assertThat(request.planSummary()).contains("+ c after [b]").contains("+ d after [c]");
        assertThat(first("APPROVAL_ESCALATED").data()).containsEntry("gate", "plan-extension");
    }

    @Test
    void theNewNodesDoNotExistUntilTheHumanApproves() throws Exception {
        WorkflowEngine engine = engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(addsCThenD(new AtomicInteger())).build());

        CompletableFuture<RunReport> future = CompletableFuture.supplyAsync(engine::execute);
        waitFor("approval", () -> !approvals.pending(RUN).isEmpty());

        assertThat(engine.run().snapshot()).hasSize(2);
        assertThat(engine.run().graph().contains(id("c"))).isFalse();
        assertThat(types()).doesNotContain("PLAN_EXTENDED");

        approvals.approve(RUN, id("b"), "alice", "plan looks right");
        RunReport report = future.get(20, TimeUnit.SECONDS);

        assertThat(report.nodeStates()).hasSize(4);
    }

    @Test
    void aRejectedPlanChangesNothingAndTheNodeIsAskedAgain() {
        AtomicInteger calls = new AtomicInteger();
        rejectOnceNodes.add("b");
        startReviewer();

        WorkflowEngine engine = engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).retry(RetryPolicy.exponential(2, Duration.ZERO))
                        .planner(addsCThenD(calls)).build());
        RunReport report = engine.execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(calls).as("planner consulted on each attempt").hasValue(2);
        assertThat(types().stream().filter("PLAN_EXTENDED"::equals).count()).as("extended exactly once").isEqualTo(1);
        assertThat(report.nodeStates()).hasSize(4);
        assertThat(types()).contains("APPROVAL_REJECTED");
    }

    @Test
    void extensionNodesKeepTheirOwnRiskLevelAndMayExtendFurther() {
        startReviewer();
        NodeBinding c = NodeBinding.builder("c", makes("c-out", "C")).planner(context -> new PlanExtension("second stage",
                List.of(spec("e", "c")), List.of(node("e", makes("e-out", "E"))))).build();
        Function<PlanContext, PlanExtension> addsC = context -> new PlanExtension("first stage",
                List.of(spec("c", true, "b")), List.of(c));

        RunReport report = engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(addsC).build()).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).containsKeys(id("c"), id("e"));
        assertThat(seenRequests).extracting(r -> r.nodeId().value()).contains("b", "c");
        assertThat(types().stream().filter("PLAN_EXTENDED"::equals).count()).isEqualTo(2);
    }

    private RunReport runWithBadExtension(PlanExtension extension, EngineConfig config) {
        startReviewer();
        return engine(config, chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(context -> extension).build()).execute();
    }

    private static final EngineConfig LIMITED = new EngineConfig(100, Duration.ofSeconds(20), 2);

    @Test
    void anExtensionThatRedefinesAnExistingNodeIsRefused() {
        RunReport report = runWithBadExtension(
                new PlanExtension("sneaky", List.of(spec("a", "b")), List.of(node("a", makes("x", "x")))), LIMITED);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("node a already exists");
        assertThat(report.nodeStates()).hasSize(2);
        assertThat(types()).doesNotContain("PLAN_EXTENDED");
    }

    @Test
    void anExtensionWithAnUnknownDependencyIsRefused() {
        RunReport report = runWithBadExtension(
                new PlanExtension("dangling", List.of(spec("c", "ghost")), List.of(node("c", makes("x", "x")))), LIMITED);

        assertThat(report.reason()).contains("depends on unknown node ghost");
    }

    @Test
    void anAddedNodeWithNoDependenciesIsRefusedBecauseItWouldStartUnattended() {
        RunReport report = runWithBadExtension(
                new PlanExtension("free-floating", List.of(spec("c")), List.of(node("c", makes("x", "x")))), LIMITED);

        assertThat(report.reason()).contains("has no dependencies and would start unattended");
    }

    @Test
    void anOversizedExtensionIsRefused() {
        RunReport report = runWithBadExtension(new PlanExtension("too big",
                List.of(spec("c", "b"), spec("d", "b"), spec("e", "b")),
                List.of(node("c", makes("c", "x")), node("d", makes("d", "x")), node("e", makes("e", "x")))), LIMITED);

        assertThat(report.reason()).contains("adds 3 nodes; the limit is 2");
    }

    @Test
    void anExtensionWithACycleIsRefused() {
        RunReport report = runWithBadExtension(new PlanExtension("loop",
                List.of(spec("c", "b", "d"), spec("d", "c")),
                List.of(node("c", makes("c", "x")), node("d", makes("d", "x")))), LIMITED);

        assertThat(report.reason()).contains("not a valid graph").contains("cycle");
    }

    @Test
    void anExtensionWhoseBindingsDoNotMatchItsNodesIsRefused() {
        RunReport report = runWithBadExtension(new PlanExtension("mismatch",
                List.of(spec("c", "b")), List.of(node("z", makes("z", "x")))), LIMITED);

        assertThat(report.reason()).contains("do not match its nodes");
    }

    @Test
    void anExtensionCannotHangOffACancelledNode() {
        AtomicReference<WorkflowEngine> holder = new AtomicReference<>();
        startReviewer();
        // b depends on a; make the planner of b try to hang a new node off a node that never completes.
        WorkflowGraph graph = WorkflowGraph.builder()
                .node("a", "a", false).node("never", "never ran", false, "a").node("b", "b", false, "a").build();
        WorkflowEngine engine = engine(graph, node("a", makes("a-out", "A")),
                NodeBinding.builder("never", context -> {
                    throw new IllegalStateException("fails for good");
                }).build(),
                NodeBinding.builder("b", context -> {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of(ProducedArtifact.of("b-out", "B"));
                }).planner(context -> new PlanExtension("after the dead node",
                        List.of(spec("c", "never")), List.of(node("c", makes("c", "x"))))).build());
        holder.set(engine);

        RunReport report = engine.execute();

        // The run's headline reason is whichever node failed first; the refusal is recorded against node b.
        AuditRecord refusal = audit.records().stream()
                .filter(r -> r.type().equals("ATTEMPT_FAILED") && "b".equals(r.nodeId())).findFirst().orElseThrow();
        assertThat(refusal.data().get("reason")).contains("depends on never, which is FAILED");
        assertThat(report.nodeStates()).doesNotContainKey(id("c"));
        assertThat(types()).doesNotContain("PLAN_EXTENDED");
    }

    @Test
    void aPlannerThatThrowsFailsTheAttemptNotTheEngine() {
        startReviewer();

        RunReport report = engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(context -> {
                    throw new IllegalStateException("cannot decide");
                }).build()).execute();

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.reason()).contains("planner error").contains("cannot decide");
        assertThat(store.latest("b-out")).isEmpty();
    }

    @Test
    void aPlannerReturningNothingLeavesThePlanUnchangedAndNeedsNoApproval() {
        RunReport report = engine(chain("a", "b"), node("a", makes("a-out", "A")),
                NodeBinding.builder("b", makes("b-out", "B")).planner(context -> null).build()).execute();

        assertThat(report.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(report.nodeStates()).hasSize(2);
        assertThat(types()).doesNotContain("PLAN_PROPOSED", "APPROVAL_REQUESTED");
    }

    // ------------------------------------------------------------ the supporting types

    @Test
    void graphsAndWorkflowsExtendWithoutChangingTheOriginal() {
        WorkflowGraph original = chain("a", "b");

        WorkflowGraph bigger = original.extendedWith(List.of(spec("c", "b")));

        assertThat(original.size()).isEqualTo(2);
        assertThat(bigger.topologicalOrder()).containsExactly(id("a"), id("b"), id("c"));
        assertThatThrownBy(() -> original.extendedWith(List.of(spec("c", "ghost")))).hasMessageContaining("unknown node ghost");
        assertThatThrownBy(() -> original.extendedWith(List.of(spec("a", "b")))).hasMessageContaining("Duplicate node id: a");
    }

    @Test
    void aRunGrowsOnlyByAddingNodesAndKeepsExistingStates() {
        WorkflowGraph original = chain("a", "b");
        var run = new io.github.vineetsaharan.orchestrator.run.WorkflowRun("r", original, CLOCK);
        run.promoteReady();
        run.transition(id("a"), RUNNING, "go");
        run.transition(id("a"), SUCCEEDED, "done");

        var added = run.extend(original.extendedWith(List.of(spec("c", "b"))));

        assertThat(added).containsExactly(id("c"));
        assertThat(run.stateOf(id("a"))).isEqualTo(SUCCEEDED);
        assertThat(run.stateOf(id("c"))).isEqualTo(PENDING);

        WorkflowGraph rewritten = WorkflowGraph.builder().node("a", "a", false).node("b", "b", true, "a")
                .node("c", "c", false, "b").build();
        assertThatThrownBy(() -> run.extend(rewritten)).hasMessageContaining("change existing node b");
        WorkflowGraph dropped = WorkflowGraph.builder().node("a", "a", false).build();
        assertThatThrownBy(() -> run.extend(dropped)).hasMessageContaining("change existing node");
    }

    @Test
    void questionsNeedAnIdAndText() {
        assertThatThrownBy(() -> Question.freeText(" ", "text", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Question.freeText("id", " ", "")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ArrayList<>(Question.choice("q", "?", null, "a", "b").options())).containsExactly("a", "b");
    }

    @Test
    void anAgentWithNoHumanChannelGetsAClearError() {
        assertThatThrownBy(() -> HumanInput.unavailable().ask(List.of(THREAT)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("No human input channel");
    }
}
