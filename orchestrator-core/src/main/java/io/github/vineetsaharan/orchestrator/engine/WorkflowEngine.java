package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.artifact.PutResult;
import io.github.vineetsaharan.orchestrator.audit.AuditLog;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.AuditingTransitionListener;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.InvalidGraphException;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.run.IllegalTransitionException;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import io.github.vineetsaharan.orchestrator.run.WorkflowRun;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Executes one run of a {@link Workflow}.
 *
 * <p>The engine owns the control flow; agents only produce proposed artifacts. For each node it checks
 * entry gates, runs the action with bounded retries and exponential backoff, tries a fallback once, checks
 * exit gates, asks a human when the node is high-impact, and only then stores the outputs. A node that
 * still fails is rolled back and the run halts; independent work already in flight is left to finish.
 *
 * <p>Every decision is written to the audit log. A run is single-use: create a new engine per run.
 */
public final class WorkflowEngine {

    private static final String ENGINE = "orchestrator";

    private static final int MAX_TOTAL_NODES = 200;

    private final String runId;
    /** Replaced (never mutated) when an accepted node extends the plan. */
    private volatile Workflow workflow;
    private final ArtifactStore store;
    private final AuditLog audit;
    private final ApprovalBroker approvals;
    private final ClarificationBroker clarifications;
    private final EngineConfig config;
    private final Clock clock;
    private final Sleeper sleeper;
    private final WorkflowRun run;

    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean resumed = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    /** Counted down when the one effective {@link #stop} has finished cancelling; {@link #finish} waits for it. */
    private final CountDownLatch stopCompleted = new CountDownLatch(1);
    private final AtomicReference<String> stopReason = new AtomicReference<>();
    private final AtomicReference<String> haltReason = new AtomicReference<>();
    private final AtomicInteger totalAttempts = new AtomicInteger();
    private final Set<NodeId> activeWorkers = ConcurrentHashMap.newKeySet();

    public WorkflowEngine(String runId, Workflow workflow, ArtifactStore store, AuditLog audit,
                          ApprovalBroker approvals, EngineConfig config, Clock clock, Sleeper sleeper) {
        this(runId, workflow, store, audit, approvals, new ClarificationBroker(clock), config, clock, sleeper);
    }

    public WorkflowEngine(String runId, Workflow workflow, ArtifactStore store, AuditLog audit,
                          ApprovalBroker approvals, ClarificationBroker clarifications, EngineConfig config,
                          Clock clock, Sleeper sleeper) {
        this.runId = runId;
        this.workflow = workflow;
        this.store = store;
        this.audit = audit;
        this.approvals = approvals;
        this.clarifications = clarifications;
        this.config = config;
        this.clock = clock;
        this.sleeper = sleeper;
        this.run = new WorkflowRun(runId, workflow.graph(), clock);
        this.run.addListener(new AuditingTransitionListener(audit));
    }

    /** Live view of node states, for dashboards and tests. */
    public WorkflowRun run() {
        return run;
    }

    public RunReport execute() {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("A run can only be executed once");
        }
        Instant startedAt = clock.instant();
        if (!resumed.get()) {
            record(null, "RUN_STARTED", ENGINE, "nodes", String.valueOf(workflow.graph().size()));
        }

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CompletionService<Void> completions = new ExecutorCompletionService<>(executor);
            int inFlight = 0;
            while (true) {
                if (!stopped.get() && haltReason.get() == null) {
                    for (NodeId id : run.promoteReady(node -> !activeWorkers.contains(node))) {
                        activeWorkers.add(id);
                        completions.submit(() -> {
                            try {
                                runNode(id);
                            } finally {
                                activeWorkers.remove(id);
                            }
                            return null;
                        });
                        inFlight++;
                    }
                }
                if (inFlight == 0) {
                    break;
                }
                try {
                    completions.take().get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    stop("engine thread interrupted", ENGINE);
                } catch (ExecutionException e) {
                    stop("unexpected engine error: " + e.getCause(), ENGINE);
                }
                inFlight--;
            }
        }
        return finish(startedAt);
    }

    /**
     * Prepares this engine to continue a run whose process died or was safe-stopped, instead of starting it from scratch.
     * Call it once, before {@link #execute()}, on an engine built from the same workflow definition, with the artifact
     * store and audit log restored from what the run left behind.
     *
     * <p>Work that finished is kept and not run again. Everything else (in flight, waiting for a person, failed, cancelled,
     * not yet started) runs again from the start; a pending approval or question is not carried over, the person is asked
     * again about the freshly produced output. Plan growth that people approved earlier is replayed from the stored
     * artifacts and must match the audit log exactly. The engine refuses, and changes nothing durable, when:
     * <ul>
     *   <li>a node with a rollback was interrupted mid-attempt and is not marked safe to rerun, because it may have changed
     *       the workspace and the means of undoing that did not survive the process;</li>
     *   <li>replaying a planner does not reproduce the approved plan extension recorded in the audit log.</li>
     * </ul>
     *
     * @param persisted the last stored state of every node that ever left PENDING
     * @throws ResumeRefusedException if resuming would mean guessing
     */
    public ResumeSummary resume(Map<NodeId, NodeState> persisted) {
        if (started.get() || !resumed.compareAndSet(false, true)) {
            throw new IllegalStateException("A run can only be resumed once, and only before it starts");
        }
        List<AuditRecord> history = audit.records().stream().filter(r -> runId.equals(r.runId())).toList();

        Set<NodeId> replayed = replayPlanExtensions(persisted, history);

        Set<NodeId> kept = new LinkedHashSet<>();
        Set<NodeId> rerun = new LinkedHashSet<>();
        List<String> unsafe = new ArrayList<>();
        for (NodeId id : workflow.graph().topologicalOrder()) {
            NodeState state = persisted.getOrDefault(id, NodeState.PENDING);
            if (state == NodeState.SUCCEEDED || state == NodeState.SKIPPED) {
                kept.add(id);
                continue;
            }
            if (state != NodeState.PENDING) {
                rerun.add(id);
            }
            NodeBinding binding = workflow.binding(id);
            if (binding.rollback() != null && !binding.safeToRerun() && IN_FLIGHT.contains(state)
                    && hasOpenAttempt(id, history)) {
                unsafe.add(id.value());
            }
        }
        if (!unsafe.isEmpty()) {
            throw new ResumeRefusedException("Node(s) " + unsafe + " were interrupted part-way and may have changed the "
                    + "workspace. Their rollback did not survive the process, so running them again could build on a "
                    + "half-applied change. Start a new run instead.");
        }
        kept.forEach(id -> run.restore(id, persisted.get(id)));
        record(null, "RUN_RESUMED", ENGINE, "kept", kept.toString(), "rerun", rerun.toString(),
                "plan_replayed", replayed.toString());
        return new ResumeSummary(kept, rerun, replayed);
    }

    private static final Set<NodeState> IN_FLIGHT = Set.of(NodeState.RUNNING, NodeState.AWAITING_APPROVAL,
            NodeState.RETRYING, NodeState.FAILED, NodeState.CANCELLED);

    /** True when the node's last attempt began and nothing in the audit log says it ended. */
    private static boolean hasOpenAttempt(NodeId id, List<AuditRecord> history) {
        long lastStart = -1;
        long lastEnd = -1;
        for (AuditRecord entry : history) {
            if (!id.value().equals(entry.nodeId())) {
                continue;
            }
            switch (entry.type()) {
                case "ATTEMPT_STARTED" -> lastStart = entry.seq();
                case "ATTEMPT_FAILED", "ROLLBACK_PERFORMED" -> lastEnd = entry.seq();
                case "NODE_TRANSITION" -> {
                    String to = entry.data().getOrDefault("to", "");
                    if (to.equals("SUCCEEDED") || to.equals("STALE")) {
                        lastEnd = entry.seq();
                    }
                }
                default -> { }
            }
        }
        return lastStart > lastEnd;
    }

    /**
     * Adds back the nodes that people approved at run time. They are rebuilt by running each finished planner on the
     * outputs it was given, then compared with what the audit log recorded; any difference means the plan can no longer
     * be reproduced and the run is not resumed.
     */
    private Set<NodeId> replayPlanExtensions(Map<NodeId, NodeState> persisted, List<AuditRecord> history) {
        Set<NodeId> added = new LinkedHashSet<>();
        Set<NodeId> examined = new HashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (NodeId id : List.copyOf(workflow.graph().topologicalOrder())) {
                if (persisted.get(id) != NodeState.SUCCEEDED || !examined.add(id)) {
                    continue;
                }
                NodeBinding binding = workflow.binding(id);
                if (binding.planner() == null) {
                    continue;
                }
                PlanExtension extension;
                try {
                    extension = binding.planner().apply(new PlanContext(runId, id, store, outputsOf(id)));
                } catch (RuntimeException e) {
                    throw new ResumeRefusedException("The plan of node " + id + " could not be replayed: " + e);
                }
                AuditRecord recorded = history.stream()
                        .filter(entry -> entry.type().equals("PLAN_EXTENDED") && id.value().equals(entry.nodeId()))
                        .reduce((first, second) -> second).orElse(null);
                boolean proposes = extension != null && !extension.isEmpty();
                if (!proposes) {
                    if (recorded != null) {
                        throw new ResumeRefusedException("Node " + id + " extended the plan before, but its stored "
                                + "outputs no longer lead to that extension.");
                    }
                    continue;
                }
                if (recorded == null) {
                    throw new ResumeRefusedException("Node " + id + " would extend the plan, but the audit log holds no "
                            + "approved extension for it.");
                }
                Workflow bigger = workflow.extendedWith(extension);
                Set<NodeId> newNodes = run.extend(bigger.graph());
                if (!newNodes.toString().equals(recorded.data().get("added"))) {
                    throw new ResumeRefusedException("Replaying node " + id + " added " + newNodes + " but the audit log "
                            + "recorded " + recorded.data().get("added") + ".");
                }
                workflow = bigger;
                added.addAll(newNodes);
                grew = true;
                break;
            }
        }
        return added;
    }

    /** The newest version each artifact has from this node, in the shape the node originally proposed it. */
    private List<ProducedArtifact> outputsOf(NodeId id) {
        List<ProducedArtifact> outputs = new ArrayList<>();
        for (String name : store.names()) {
            ArtifactVersion mine = null;
            for (ArtifactVersion version : store.history(name)) {
                if (id.equals(version.producerNode())) {
                    mine = version;
                }
            }
            if (mine != null) {
                outputs.add(new ProducedArtifact(name, mine.content(), mine.inputs(), mine.rationale()));
            }
        }
        return outputs;
    }

    /**
     * Safe-stop: no new node starts, waiting approvals are released, and every unfinished node is
     * cancelled. Safe to call from any thread, any number of times; only the first call has an effect.
     *
     * <p>The run's report is not produced until that first call has finished: releasing a waiting approval, or a node
     * noticing the flag, can end the run while the stopping thread is still part-way through cancelling, and the report
     * would then show nodes that were about to be cancelled as still running. The wait is a signal, not a lock, because
     * {@code stop} can be called from inside a transition listener, which runs under the run's own lock.
     */
    public void stop(String reason, String actor) {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        try {
            stopReason.set(reason);
            record(null, "SAFE_STOP", actor, "reason", reason);
            approvals.cancelRun(runId);
            clarifications.cancelRun(runId);
            run.cancelAll("safe-stop: " + reason);
        } finally {
            stopCompleted.countDown();
        }
    }

    /**
     * Tells the engine that the output of {@code changed} is different from what downstream work used
     * (for example a human edited the requirements mid-run). Finished or running downstream nodes become
     * stale and are re-run; unstarted ones simply pick up the new output.
     */
    public Set<NodeId> outputChanged(NodeId changed, String reason) {
        Set<NodeId> invalidated = run.invalidateDownstream(changed, reason);
        invalidated.forEach(node -> approvals.withdraw(runId, node));
        if (!invalidated.isEmpty()) {
            record(changed.value(), "REPLAN", ENGINE, "reason", reason, "invalidated", invalidated.toString());
        }
        return invalidated;
    }

    // ---------------------------------------------------------------- per-node execution

    private void runNode(NodeId id) {
        NodeBinding binding = workflow.binding(id);
        NodeSpec spec = workflow.graph().node(id);
        try {
            executeNode(id, binding, spec.highImpact() || binding.requiresApproval());
        } catch (StopSignal ignored) {
            // the run was safe-stopped; state and audit were already handled by stop()
        } catch (IllegalTransitionException e) {
            if (stopped.get()) {
                return;
            }
            if (run.stateOf(id) == NodeState.STALE) {
                record(id.value(), "OUTPUT_DISCARDED", ENGINE, "reason", "upstream changed while the node was running");
                return;
            }
            stop("engine error on node " + id + ": " + e.getMessage(), ENGINE);
        } catch (RuntimeException e) {
            stop("engine error on node " + id + ": " + e, ENGINE);
        }
    }

    private void executeNode(NodeId id, NodeBinding binding, boolean needsApproval) {
        NodeBinding.SkipRule skip = binding.skipRule();
        if (skip != null && skip.condition().test(new GateContext(runId, id, store, List.of()))) {
            run.transition(id, NodeState.SKIPPED, skip.reason());
            record(id.value(), "NODE_SKIPPED", ENGINE, "reason", skip.reason());
            return;
        }
        run.transition(id, NodeState.RUNNING, "started");

        GateContext entryContext = new GateContext(runId, id, store, List.of());
        for (Gate gate : binding.entryGates()) {
            GateResult result = gate.check(entryContext);
            if (!result.passed()) {
                record(id.value(), "GATE_FAILED", ENGINE, "phase", "entry", "gate", gate.name(), "message", result.message());
                if (result.critical()) {
                    stop("critical entry gate '" + gate.name() + "' failed on " + id + ": " + result.message(), ENGINE);
                    throw new StopSignal();
                }
                failForGood(id, binding, "entry gate '" + gate.name() + "' failed: " + result.message(), 0);
                return;
            }
        }

        int primaryAttempts = binding.retry().maxAttempts();
        int attemptsAllowed = primaryAttempts + (binding.fallback() != null ? 1 : 0);
        List<String> feedback = new ArrayList<>();
        String lastFailure = "";

        for (int attempt = 1; attempt <= attemptsAllowed; attempt++) {
            boolean isFallback = attempt > primaryAttempts;
            checkNotStopped();
            if (this.totalAttempts.incrementAndGet() > config.maxTotalAttempts()) {
                stop("attempt budget of " + config.maxTotalAttempts() + " exhausted", ENGINE);
                throw new StopSignal();
            }
            record(id.value(), "ATTEMPT_STARTED", binding.actor(), "attempt", String.valueOf(attempt),
                    "fallback", String.valueOf(isFallback));

            NodeContext context = new NodeContext(runId, id, attempt, isFallback, feedback, store, stopped::get,
                    humanInput(id, binding.actor()));
            List<ProducedArtifact> outputs = List.of();
            String failure = null;
            try {
                outputs = (isFallback ? binding.fallback() : binding.action()).execute(context);
            } catch (Exception e) {
                failure = "agent error: " + e;
            }
            checkNotStopped();

            if (failure == null) {
                failure = validateInputs(outputs);
            }
            AtomicBoolean escalated = new AtomicBoolean();
            if (failure == null) {
                failure = checkExitGates(id, binding, outputs, escalated);
            }
            PlanExtension extension = null;
            if (failure == null && binding.planner() != null) {
                try {
                    extension = binding.planner().apply(new PlanContext(runId, id, store, outputs));
                } catch (RuntimeException e) {
                    failure = "planner error: " + e;
                }
                if (failure == null && extension != null && !extension.isEmpty()) {
                    failure = validateExtension(extension);
                    if (failure == null) {
                        record(id.value(), "PLAN_PROPOSED", binding.actor(), "reason", extension.reason(), "plan", extension.describe());
                    }
                } else {
                    extension = null;
                }
            }
            // Growing the plan is always a human decision, whatever the node's own risk level.
            boolean changesPlan = failure == null && extension != null;
            if (changesPlan && !needsApproval && !escalated.get()) {
                record(id.value(), "APPROVAL_ESCALATED", ENGINE, "gate", "plan-extension",
                        "message", "the node proposes to add " + extension.specs().size() + " nodes to the plan");
            }
            if (failure == null && (needsApproval || escalated.get() || changesPlan)) {
                failure = awaitApproval(id, binding, outputs, extension == null ? "" : extension.describe());
            }
            if (failure == null) {
                commit(id, binding, outputs, attempt, isFallback, extension);
                return;
            }

            lastFailure = failure;
            feedback.add(failure);
            record(id.value(), "ATTEMPT_FAILED", binding.actor(), "attempt", String.valueOf(attempt), "reason", failure);
            run.transition(id, NodeState.FAILED, failure);

            if (attempt < attemptsAllowed) {
                boolean nextIsFallback = attempt + 1 > primaryAttempts;
                run.transition(id, NodeState.RETRYING, nextIsFallback ? "primary attempts exhausted, trying fallback"
                        : "retrying after: " + failure);
                if (!nextIsFallback) {
                    pause(binding.retry().backoffAfter(attempt));
                }
                run.transition(id, NodeState.RUNNING, "attempt " + (attempt + 1));
            }
        }
        failForGood(id, binding, lastFailure, attemptsAllowed);
    }

    private String validateInputs(List<ProducedArtifact> outputs) {
        for (ProducedArtifact output : outputs) {
            for (ArtifactRef input : output.inputs()) {
                try {
                    store.get(input);
                } catch (IllegalArgumentException e) {
                    return "output '" + output.name() + "' cites unknown input " + input;
                }
            }
        }
        return null;
    }

    private String checkExitGates(NodeId id, NodeBinding binding, List<ProducedArtifact> outputs,
                                  AtomicBoolean escalated) {
        GateContext context = new GateContext(runId, id, store, outputs);
        for (Gate gate : binding.exitGates()) {
            GateResult result = gate.check(context);
            if (result.passed() && result.requiresApproval()) {
                escalated.set(true);
                record(id.value(), "APPROVAL_ESCALATED", ENGINE, "gate", gate.name(), "message", result.message());
            }
            if (!result.passed()) {
                record(id.value(), "GATE_FAILED", ENGINE, "phase", "exit", "gate", gate.name(), "message", result.message());
                if (result.critical()) {
                    stop("critical exit gate '" + gate.name() + "' failed on " + id + ": " + result.message(), ENGINE);
                    throw new StopSignal();
                }
                return "exit gate '" + gate.name() + "' failed: " + result.message();
            }
        }
        return null;
    }

    /** Returns null when approved, or the failure reason when rejected. */
    private String awaitApproval(NodeId id, NodeBinding binding, List<ProducedArtifact> outputs, String planSummary) {
        run.transition(id, NodeState.AWAITING_APPROVAL, "awaiting human approval");
        record(id.value(), "APPROVAL_REQUESTED", binding.actor(), "outputs", String.valueOf(outputs.size()));
        CompletableFuture<ApprovalDecision> future = approvals.request(
                new ApprovalRequest(runId, id, binding.actor(), outputs, clock.instant(), planSummary));
        // A stop sets the flag first and clears the broker second. A request filed before the clear is released by it; one
        // filed after is caught here. Without this check it would wait out the whole approval timeout.
        if (stopped.get()) {
            approvals.withdraw(runId, id);
            throw new StopSignal();
        }
        ApprovalDecision decision;
        try {
            decision = future.get(config.approvalTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            approvals.withdraw(runId, id);
            stop("approval for " + id + " timed out after " + config.approvalTimeout(), ENGINE);
            throw new StopSignal();
        } catch (CancellationException e) {
            throw new StopSignal();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop("interrupted while waiting for approval of " + id, ENGINE);
            throw new StopSignal();
        } catch (ExecutionException e) {
            stop("approval for " + id + " failed: " + e.getCause(), ENGINE);
            throw new StopSignal();
        }
        record(id.value(), decision.approved() ? "APPROVAL_GRANTED" : "APPROVAL_REJECTED", decision.approver(),
                "comment", decision.comment());
        if (decision.approved()) {
            return null;
        }
        return "rejected by " + decision.approver() + (decision.comment().isBlank() ? "" : ": " + decision.comment());
    }

    private void commit(NodeId id, NodeBinding binding, List<ProducedArtifact> outputs, int attempt, boolean isFallback,
                        PlanExtension extension) {
        NodeState expected = run.stateOf(id);
        if (expected != NodeState.RUNNING && expected != NodeState.AWAITING_APPROVAL) {
            throw new IllegalTransitionException(id, expected, NodeState.SUCCEEDED);
        }
        List<String> stored = new ArrayList<>();
        for (ProducedArtifact output : outputs) {
            PutResult result = store.put(output.name(), output.content(), binding.actor(), id, output.inputs(),
                    output.rationale());
            stored.add(result.artifact().ref().toString());
            record(id.value(), "ARTIFACT_STORED", binding.actor(), "artifact", result.artifact().ref().toString(),
                    "hash", result.artifact().contentHash(), "changed", String.valueOf(result.changed()));
        }
        if (extension != null) {
            // Added before this node is marked SUCCEEDED, so the run can never look finished in between.
            Workflow extended = workflow.extendedWith(extension);
            Set<NodeId> added = run.extend(extended.graph());
            workflow = extended;
            record(id.value(), "PLAN_EXTENDED", binding.actor(), "reason", extension.reason(), "added", added.toString(),
                    "because_of", String.join(",", stored), "plan", extension.describe());
        }
        run.transition(id, NodeState.SUCCEEDED, isFallback ? "succeeded via fallback" : "succeeded on attempt " + attempt);
        if (isFallback) {
            record(id.value(), "FALLBACK_USED", binding.actor(), "attempt", String.valueOf(attempt));
        }
    }

    /** Why an extension may not be applied, or null if it is acceptable. Existing nodes can never be changed. */
    private String validateExtension(PlanExtension extension) {
        if (extension.specs().size() != extension.bindings().size()) {
            return "plan extension must give each added node exactly one binding";
        }
        if (extension.specs().size() > config.maxPlanExtensionNodes()) {
            return "plan extension adds " + extension.specs().size() + " nodes; the limit is " + config.maxPlanExtensionNodes();
        }
        Workflow current = workflow;
        if (current.graph().size() + extension.specs().size() > MAX_TOTAL_NODES) {
            return "plan would exceed " + MAX_TOTAL_NODES + " nodes";
        }
        Set<NodeId> newIds = new LinkedHashSet<>();
        for (var spec : extension.specs()) {
            if (!newIds.add(spec.id())) {
                return "plan extension adds node " + spec.id() + " twice";
            }
            if (current.graph().contains(spec.id())) {
                return "node " + spec.id() + " already exists; an extension cannot change existing nodes";
            }
        }
        Set<NodeId> bound = new LinkedHashSet<>();
        extension.bindings().forEach(b -> bound.add(b.id()));
        if (!bound.equals(newIds)) {
            return "plan extension bindings " + bound + " do not match its nodes " + newIds;
        }
        for (var spec : extension.specs()) {
            if (spec.dependsOn().isEmpty()) {
                return "added node " + spec.id() + " has no dependencies and would start unattended; it must follow existing work";
            }
            for (NodeId dep : spec.dependsOn()) {
                if (newIds.contains(dep)) {
                    continue;
                }
                if (!current.graph().contains(dep)) {
                    return "added node " + spec.id() + " depends on unknown node " + dep;
                }
                NodeState state = run.stateOf(dep);
                if (state == NodeState.CANCELLED || state == NodeState.ROLLED_BACK || state == NodeState.FAILED) {
                    return "added node " + spec.id() + " depends on " + dep + ", which is " + state + " and will never complete";
                }
            }
        }
        try {
            current.graph().extendedWith(extension.specs());
        } catch (InvalidGraphException e) {
            return "plan extension is not a valid graph: " + e.getMessage();
        }
        return null;
    }

    /** Lets a running node ask a person questions and wait for named answers. */
    private HumanInput humanInput(NodeId id, String actor) {
        return questions -> {
            checkNotStopped();
            record(id.value(), "CLARIFICATION_REQUESTED", actor, "questions",
                    questions.stream().map(Question::id).collect(Collectors.joining(",")));
            CompletableFuture<ClarificationAnswers> future =
                    clarifications.request(new ClarificationRequest(runId, id, actor, questions, clock.instant()));
            if (stopped.get()) { // same ordering argument as for approvals
                clarifications.withdraw(runId, id);
                throw new StopSignal();
            }
            ClarificationAnswers answers;
            try {
                answers = future.get(config.approvalTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                clarifications.withdraw(runId, id);
                stop("questions for " + id + " went unanswered for " + config.approvalTimeout(), ENGINE);
                throw new StopSignal();
            } catch (CancellationException e) {
                throw new StopSignal();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stop("interrupted while waiting for answers for " + id, ENGINE);
                throw new StopSignal();
            } catch (ExecutionException e) {
                stop("questions for " + id + " failed: " + e.getCause(), ENGINE);
                throw new StopSignal();
            }
            List<String> data = new ArrayList<>(List.of("answered_by", answers.answeredBy()));
            answers.values().forEach((question, answer) -> {
                data.add("answer." + question);
                data.add(answer);
            });
            record(id.value(), "CLARIFICATION_ANSWERED", answers.answeredBy(), data.toArray(String[]::new));
            return answers.values();
        };
    }

    private void failForGood(NodeId id, NodeBinding binding, String reason, int attempts) {
        if (run.stateOf(id) == NodeState.RUNNING) {
            run.transition(id, NodeState.FAILED, reason);
        }
        if (binding.rollback() != null) {
            try {
                binding.rollback().rollback(new NodeContext(runId, id, attempts, false, List.of(), store, stopped::get));
                record(id.value(), "ROLLBACK_PERFORMED", binding.actor(), "after", reason);
                run.transition(id, NodeState.ROLLED_BACK, "rolled back after: " + reason);
            } catch (Exception e) {
                record(id.value(), "ROLLBACK_FAILED", binding.actor(), "error", String.valueOf(e));
                stop("rollback of " + id + " failed: " + e, ENGINE);
                throw new StopSignal();
            }
        } else {
            record(id.value(), "NO_ROLLBACK_DEFINED", ENGINE, "after", reason);
        }
        String halt = "node " + id + " failed: " + reason;
        if (haltReason.compareAndSet(null, halt)) {
            record(id.value(), "RUN_HALTED", ENGINE, "reason", halt);
        }
    }

    // ---------------------------------------------------------------- helpers

    private RunReport finish(Instant startedAt) {
        RunStatus status;
        String reason;
        if (stopped.get()) {
            awaitStopCompleted();
            status = RunStatus.STOPPED;
            reason = stopReason.get();
        } else if (haltReason.get() != null) {
            run.cancelNotStarted("halted: " + haltReason.get());
            status = RunStatus.FAILED;
            reason = haltReason.get();
        } else if (run.isSuccessful()) {
            status = RunStatus.SUCCEEDED;
            reason = "";
        } else {
            run.cancelNotStarted("no further progress possible");
            status = RunStatus.FAILED;
            reason = "no further progress possible";
        }
        record(null, "RUN_FINISHED", ENGINE, "status", status.name(), "reason", reason);
        return new RunReport(runId, status, reason, run.snapshot(), startedAt, clock.instant());
    }

    /** Waits for the stop that set the flag to finish; it only releases and cancels in memory, so the wait is short. */
    private void awaitStopCompleted() {
        boolean interrupted = false;
        while (true) {
            try {
                stopCompleted.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void pause(java.time.Duration duration) {
        if (duration.isZero()) {
            return;
        }
        try {
            sleeper.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop("interrupted during retry backoff", ENGINE);
            throw new StopSignal();
        }
    }

    private void checkNotStopped() {
        if (stopped.get()) {
            throw new StopSignal();
        }
    }

    private void record(String nodeId, String type, String actor, String... keyValues) {
        Map<String, String> data = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            data.put(keyValues[i], keyValues[i + 1] == null ? "" : keyValues[i + 1]);
        }
        audit.append(runId, type, nodeId, actor, data);
    }

    /** Unwinds a node's execution once the run has been safe-stopped. Carries no information. */
    private static final class StopSignal extends RuntimeException {
        StopSignal() {
            super(null, null, false, false);
        }
    }
}
