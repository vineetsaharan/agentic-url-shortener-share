package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.agents.workflow.AmbiguousReplay;
import io.github.vineetsaharan.api.common.ApiException;
import io.github.vineetsaharan.api.config.ApiProperties;
import io.github.vineetsaharan.api.run.RunDtos.ApprovalView;
import io.github.vineetsaharan.api.run.RunDtos.AuditEntry;
import io.github.vineetsaharan.api.run.RunDtos.NodeView;
import io.github.vineetsaharan.api.run.RunDtos.ProposedView;
import io.github.vineetsaharan.api.run.RunDtos.QuestionSetView;
import io.github.vineetsaharan.api.run.RunDtos.QuestionView;
import io.github.vineetsaharan.api.run.RunDtos.RunDetail;
import io.github.vineetsaharan.api.run.RunDtos.RunSummary;
import io.github.vineetsaharan.cli.DemoRunner;
import io.github.vineetsaharan.cli.Reviewer;
import io.github.vineetsaharan.orchestrator.audit.AuditIntegrityException;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.ClarificationRequest;
import io.github.vineetsaharan.orchestrator.engine.ResumeRefusedException;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.metrics.MetricsCalculator;
import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;
import io.github.vineetsaharan.orchestrator.persistence.RunJournal;
import io.github.vineetsaharan.orchestrator.persistence.RunRecord;
import io.github.vineetsaharan.orchestrator.persistence.RunSnapshot;
import io.github.vineetsaharan.orchestrator.persistence.StoredNode;
import io.github.vineetsaharan.orchestrator.persistence.StoredRunStatus;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.PrintStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Starts runs in the background and gives reviewers a way to see and steer them. It holds no decision logic: approvals
 * and answers go straight to the engine's brokers under the authenticated reviewer's name.
 */
@Service
public class RunService {

    private static final Logger LOG = LoggerFactory.getLogger(RunService.class);
    private static final int MAX_REQUEST_CHARS = 500;
    private static final int MAX_COMMENT_CHARS = 1000;
    private static final int MAX_EVENTS_PER_CALL = 500;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private static final int MAX_LISTED_RUNS = 200;
    private static final Duration RESUME_HANDSHAKE = Duration.ofSeconds(15);
    /** The shape of every id this service issues; anything else never reaches the file system. */
    private static final Pattern RUN_ID = Pattern.compile("[a-z]+-\\d{8}-\\d{6}-[0-9a-f]{4}");

    private final ApiProperties properties;
    private final BuildRunners buildRunners;
    private final Clock clock;
    private final Sleeper sleeper;
    private final RunJournal journal;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, ManagedRun> runs = new LinkedHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public RunService(ApiProperties properties, BuildRunners buildRunners, Clock clock, Sleeper sleeper, RunJournal journal) {
        this.properties = properties;
        this.buildRunners = buildRunners;
        this.clock = clock;
        this.sleeper = sleeper;
        this.journal = journal;
    }

    /**
     * A run still recorded as RUNNING when the service starts belongs to a process that died. It is marked INTERRUPTED and
     * left for a person to resume; nothing is restarted unattended. This assumes one service per database.
     */
    @PostConstruct
    void markRunsFromAPreviousProcessInterrupted() {
        for (RunRecord run : journal.markAllRunningInterrupted("the orchestrator process stopped while this run was in progress")) {
            LOG.warn("Run {} was in progress when the service last stopped and is now INTERRUPTED; resume it to continue.", run.runId());
        }
    }

    // ------------------------------------------------------------------ starting

    public RunSummary start(String scenarioName, String request, String startedBy) {
        String scenario = scenarioName == null ? "" : scenarioName.toLowerCase(Locale.ROOT).strip();
        if (!List.of("greenfield", "brownfield", "ambiguous").contains(scenario)) {
            throw ApiException.badRequest("scenario must be one of greenfield, brownfield, ambiguous");
        }
        if (request != null && !scenario.equals("ambiguous")) {
            throw ApiException.badRequest("request only applies to the ambiguous scenario");
        }
        if (request != null && (request.isBlank() || request.length() > MAX_REQUEST_CHARS)) {
            throw ApiException.badRequest("request must be 1 to " + MAX_REQUEST_CHARS + " characters");
        }
        String text = request == null ? AmbiguousReplay.VAGUE_REQUEST : request.strip();

        ManagedRun run;
        synchronized (this) {
            long active = runs.values().stream().filter(r -> !r.finished()).count();
            if (active >= properties.maxActiveRuns()) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many active runs",
                        "Only " + properties.maxActiveRuns() + " runs may be active at once. Wait for one to finish or stop it.");
            }
            String id = scenario + "-" + STAMP.format(clock.instant()) + "-" + HexFormat.of().formatHex(randomBytes(2));
            Path directory = properties.runsPath().resolve(id);
            run = new ManagedRun(id, scenario, startedBy, clock.instant(), directory);
            // Recorded before anything runs: a run the journal does not know about could never be resumed.
            journal.register(RunRecord.started(id, scenario, scenario.equals("ambiguous") ? text : "", startedBy,
                    run.startedAt, directory.toString()));
            runs.put(id, run);
        }
        executor.execute(() -> execute(run, text));
        return summary(run);
    }

    private DemoRunner demoRunner() {
        return new DemoRunner(new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8),
                buildRunners::forWorkspace, clock, sleeper, journal);
    }

    private void execute(ManagedRun run, String request) {
        try {
            Files.createDirectories(run.directory);
            DemoRunner runner = demoRunner();
            ApiReviewer reviewer = new ApiReviewer(run);
            Path repository = properties.repositoryPath();
            run.result = switch (run.scenario) {
                case "greenfield" -> runner.runGreenfield(repository, run.directory, reviewer, properties.approvalTimeout());
                case "brownfield" -> runner.runBrownfield(repository, run.directory, reviewer, properties.approvalTimeout());
                default -> runner.runAmbiguous(repository, run.directory, request, reviewer, properties.approvalTimeout());
            };
        } catch (Exception | Error e) {
            fail(run, e);
        } finally {
            run.finishedAt = clock.instant();
            evictOldFinishedRuns();
        }
    }

    /** The run could not be carried out at all: remember that in memory and in the journal. */
    private void fail(ManagedRun run, Throwable cause) {
        LOG.error("Run {} failed to execute", run.id, cause);
        run.error = "The run could not be executed. See the service log.";
        try {
            journal.finish(run.id, StoredRunStatus.ERROR, run.error, clock.instant());
        } catch (RuntimeException journalDown) {
            LOG.error("Run {} could not be marked as failed in the journal", run.id, journalDown);
        }
    }

    // ------------------------------------------------------------------ resuming

    /**
     * Continues a run that was interrupted by a crash or safe-stopped, from what the journal and the run's audit log hold.
     * A person asks for this; nothing resumes on its own. The call returns once the run is back up, or fails with the
     * reason it could not be resumed, in which case the run stays exactly as it was.
     */
    public RunSummary resume(String runId, String reviewer) {
        RunRecord stored = journal.find(runId).orElseThrow(() -> ApiException.notFound("No run with id " + runId + "."));
        if (!stored.status().isResumable()) {
            throw ApiException.conflict("Only an interrupted or stopped run can be resumed; this one is " + stored.status() + ".");
        }
        Path directory = runDirectory(runId);
        if (!Files.isDirectory(directory)) {
            throw ApiException.conflict("The run's files are no longer on disk, so it cannot be resumed.");
        }
        ManagedRun run;
        synchronized (this) {
            ManagedRun current = runs.get(runId);
            if (current != null && !current.finished()) {
                throw ApiException.conflict("The run is still active in this service.");
            }
            long active = runs.values().stream().filter(r -> !r.finished()).count();
            if (active >= properties.maxActiveRuns()) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many active runs",
                        "Only " + properties.maxActiveRuns() + " runs may be active at once. Wait for one to finish or stop it.");
            }
            try {
                journal.markResumed(runId); // atomic: if two people resume at once, one of them loses here
            } catch (IllegalStateException lostTheClaim) {
                throw ApiException.conflict("The run changed state or was resumed by someone else; check its state and try again.");
            }
            run = new ManagedRun(runId, stored.scenario(), stored.startedBy(), stored.startedAt(), directory, reviewer);
            runs.put(runId, run);
        }
        RunSnapshot snapshot = journal.load(runId);
        executor.execute(() -> executeResume(run, snapshot));
        try {
            run.ready.get(RESUME_HANDSHAKE.toSeconds(), TimeUnit.SECONDS);
        } catch (ExecutionException refused) {
            throw ApiException.conflict(refusalMessage(refused.getCause()));
        } catch (TimeoutException stillPreparing) {
            // the run is being set up and will report itself; nothing to refuse
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return summary(run);
    }

    private void executeResume(ManagedRun run, RunSnapshot snapshot) {
        try {
            run.result = demoRunner().resume(run.scenario, properties.repositoryPath(), run.directory, snapshot,
                    new ApiReviewer(run), properties.approvalTimeout());
        } catch (Exception | Error e) {
            if (run.ready.isDone()) {
                fail(run, e); // it was running when it broke: an ordinary failure
            } else {
                refuseResume(run, e);
            }
        } finally {
            if (run.ready.isDone() && !run.ready.isCompletedExceptionally()) {
                run.finishedAt = clock.instant();
                evictOldFinishedRuns();
            }
        }
    }

    /** The resume stopped before the run could continue: put the run back as it was and tell the caller why. */
    private void refuseResume(ManagedRun run, Throwable cause) {
        String message = refusalMessage(cause);
        if (cause instanceof ResumeRefusedException) {
            LOG.warn("Run {} was not resumed: {}", run.id, message);
        } else {
            LOG.warn("Run {} was not resumed: {}", run.id, message, cause);
        }
        try {
            journal.markInterrupted(run.id, "resume refused: " + message);
        } catch (RuntimeException journalDown) {
            LOG.error("Run {} could not be returned to INTERRUPTED in the journal", run.id, journalDown);
        }
        synchronized (this) {
            runs.remove(run.id, run);
        }
        run.ready.completeExceptionally(cause);
    }

    private static String refusalMessage(Throwable cause) {
        if (cause instanceof ResumeRefusedException refused) {
            return refused.getMessage();
        }
        if (cause instanceof AuditIntegrityException) {
            return "The run's audit log failed verification, so the run was not resumed. " + cause.getMessage();
        }
        return "The run could not be resumed; its stored state is inconsistent. See the service log.";
    }

    /** Where a run's files live, derived from its id and never from a stored path. */
    private Path runDirectory(String runId) {
        if (!RUN_ID.matcher(runId).matches()) {
            throw ApiException.notFound("No run with id " + runId + ".");
        }
        Path root = properties.runsPath();
        Path directory = root.resolve(runId).normalize();
        if (!directory.startsWith(root)) {
            throw ApiException.notFound("No run with id " + runId + ".");
        }
        return directory;
    }

    private synchronized void evictOldFinishedRuns() {
        List<ManagedRun> finished = runs.values().stream().filter(ManagedRun::finished)
                .sorted(Comparator.comparing((ManagedRun r) -> r.startedAt)).toList();
        for (int i = 0; i < finished.size() - properties.maxRetainedRuns(); i++) {
            runs.remove(finished.get(i).id);
        }
    }

    // ------------------------------------------------------------------ reading

    /** Runs this process holds, plus every other run the journal remembers (finished, evicted, or from before a restart). */
    public List<RunSummary> list() {
        Map<String, RunSummary> merged = new LinkedHashMap<>();
        synchronized (this) {
            runs.values().forEach(r -> merged.put(r.id, summary(r)));
        }
        for (RunRecord stored : journal.runs()) {
            merged.putIfAbsent(stored.runId(), summary(stored));
        }
        return merged.values().stream().sorted(Comparator.comparing(RunSummary::startedAt).reversed())
                .limit(MAX_LISTED_RUNS).toList();
    }

    private synchronized Optional<ManagedRun> held(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    public RunDetail detail(String runId) {
        Optional<ManagedRun> held = held(runId);
        if (held.isEmpty()) {
            return storedDetail(journal.find(runId).orElseThrow(() -> ApiException.notFound("No run with id " + runId + ".")));
        }
        ManagedRun run = held.get();
        Reviewer.Session session = run.session;
        List<NodeView> nodes = new ArrayList<>();
        List<ApprovalView> approvals = new ArrayList<>();
        List<QuestionSetView> questions = new ArrayList<>();
        int auditEntries = 0;
        if (session != null) {
            Map<NodeId, NodeState> states = session.run().snapshot();
            for (NodeId id : session.run().graph().topologicalOrder()) {
                NodeSpec spec = session.run().graph().node(id);
                nodes.add(new NodeView(id.value(), spec.description(),
                        spec.dependsOn().stream().map(NodeId::value).sorted().toList(), spec.highImpact(),
                        states.getOrDefault(id, NodeState.PENDING).name()));
            }
            if (!run.finished()) {
                session.broker().pending(run.id).forEach(a -> approvals.add(approvalView(a)));
                session.clarifications().pending(run.id).forEach(q -> questions.add(questionView(q)));
            }
            auditEntries = session.audit().records().size();
        }
        DemoRunner.Result result = run.result;
        return new RunDetail(run.id, run.scenario, run.state(), reason(run), run.startedAt, run.finishedAt,
                !approvals.isEmpty() || !questions.isEmpty(), nodes, approvals, questions, auditEntries,
                result == null ? null : result.verification().valid(), result == null ? null : result.metrics());
    }

    public List<AuditEntry> events(String runId, long after) {
        Optional<ManagedRun> held = held(runId);
        List<AuditRecord> records;
        if (held.isEmpty()) {
            journal.find(runId).orElseThrow(() -> ApiException.notFound("No run with id " + runId + "."));
            records = storedAudit(runId).records();
        } else if (held.get().session == null) {
            return List.of();
        } else {
            records = held.get().session.audit().records();
        }
        List<AuditEntry> entries = new ArrayList<>();
        for (AuditRecord record : records) {
            if (record.seq() > after) {
                entries.add(new AuditEntry(record.seq(), record.timestamp(), record.type(), record.nodeId(), record.actor(),
                        record.data(), record.hash()));
                if (entries.size() == MAX_EVENTS_PER_CALL) {
                    break;
                }
            }
        }
        return entries;
    }

    public String report(String runId) {
        Optional<ManagedRun> held = held(runId);
        Path file;
        if (held.isPresent()) {
            if (held.get().result == null) {
                throw ApiException.conflict("The run has not finished, so there is no report yet.");
            }
            file = held.get().result.reportFile();
        } else {
            journal.find(runId).orElseThrow(() -> ApiException.notFound("No run with id " + runId + "."));
            file = runDirectory(runId).resolve("report.md");
            if (!Files.isRegularFile(file)) {
                throw ApiException.conflict("The run has not finished, so there is no report yet.");
            }
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.error("Cannot read report of run {}", runId, e);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Server error", "The report could not be read.");
        }
    }

    /**
     * Reliability figures computed from audit logs: every finished run this process holds, plus the newest runs the journal
     * remembers that it does not, so the figures do not reset to zero when the service restarts.
     */
    public ReliabilityMetrics metrics() {
        List<AuditRecord> all = new ArrayList<>();
        List<ManagedRun> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(runs.values());
        }
        snapshot.stream().filter(r -> r.result != null && r.session != null)
                .forEach(r -> all.addAll(r.session.audit().records()));
        Set<String> counted = new HashSet<>();
        snapshot.forEach(r -> counted.add(r.id));
        journal.runs().stream().filter(r -> !counted.contains(r.runId()) && r.status() != StoredRunStatus.RUNNING)
                .limit(properties.maxRetainedRuns())
                .forEach(r -> all.addAll(storedAudit(r.runId()).records()));
        return MetricsCalculator.compute(all);
    }

    // ------------------------------------------------------------------ steering

    public void decide(String runId, String nodeId, String decision, String comment, String reviewer) {
        ManagedRun run = liveRun(runId);
        NodeId node = knownNode(run, nodeId);
        if (comment != null && comment.length() > MAX_COMMENT_CHARS) {
            throw ApiException.badRequest("comment must be at most " + MAX_COMMENT_CHARS + " characters");
        }
        String normalized = decision == null ? "" : decision.toLowerCase(Locale.ROOT).strip();
        try {
            switch (normalized) {
                case "approve" -> run.session.broker().approve(run.id, node, reviewer, comment);
                case "reject" -> run.session.broker().reject(run.id, node, reviewer, comment);
                default -> throw ApiException.badRequest("decision must be approve or reject");
            }
        } catch (IllegalStateException nothingPending) {
            throw ApiException.conflict("Nothing is waiting for approval on " + nodeId + ".");
        }
    }

    public void answer(String runId, String nodeId, Map<String, String> answers, String reviewer) {
        ManagedRun run = liveRun(runId);
        NodeId node = knownNode(run, nodeId);
        if (answers == null || answers.isEmpty()) {
            throw ApiException.badRequest("answers are required");
        }
        try {
            run.session.clarifications().answer(run.id, node, reviewer, answers);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.badRequest(invalid.getMessage());
        } catch (IllegalStateException nothingPending) {
            throw ApiException.conflict("No questions are waiting on " + nodeId + ".");
        }
    }

    public void stop(String runId, String reason, String reviewer) {
        ManagedRun run = find(runId);
        if (run.finished()) {
            throw ApiException.conflict("The run has already finished.");
        }
        if (run.session == null) {
            throw ApiException.conflict("The run is still starting; try again in a moment.");
        }
        String why = reason == null || reason.isBlank() ? "stopped by " + reviewer : reason.strip();
        if (why.length() > 300) {
            throw ApiException.badRequest("reason must be at most 300 characters");
        }
        run.session.control().stop(why, reviewer);
    }

    // ------------------------------------------------------------------ helpers

    private ManagedRun find(String runId) {
        ManagedRun run = held(runId).orElse(null);
        if (run == null) {
            if (journal.find(runId).isPresent()) {
                throw ApiException.conflict("The run is not active in this service. If it is interrupted or stopped, resume it first.");
            }
            throw ApiException.notFound("No run with id " + runId + ".");
        }
        return run;
    }

    private ManagedRun liveRun(String runId) {
        ManagedRun run = find(runId);
        if (run.finished()) {
            throw ApiException.conflict("The run has already finished.");
        }
        if (run.session == null) {
            throw ApiException.conflict("The run is still starting; nothing is waiting yet.");
        }
        return run;
    }

    private static NodeId knownNode(ManagedRun run, String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            throw ApiException.badRequest("node id is required");
        }
        NodeId node = new NodeId(nodeId);
        if (!run.session.run().graph().contains(node)) {
            throw ApiException.notFound("The run has no node " + nodeId + ".");
        }
        return node;
    }

    private RunSummary summary(ManagedRun run) {
        Reviewer.Session session = run.session;
        boolean waiting = session != null && !run.finished()
                && (!session.broker().pending(run.id).isEmpty() || !session.clarifications().pending(run.id).isEmpty());
        return new RunSummary(run.id, run.scenario, run.state(), reason(run), run.startedAt, run.finishedAt, waiting);
    }

    private static RunSummary summary(RunRecord stored) {
        return new RunSummary(stored.runId(), stored.scenario(), stored.status().name(), stored.reason(), stored.startedAt(),
                stored.finishedAt(), false);
    }

    /** A run this process does not hold, drawn from what the journal and its audit log remember. */
    private RunDetail storedDetail(RunRecord stored) {
        RunSnapshot snapshot = journal.load(stored.runId());
        List<NodeView> nodes = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        List<StoredNode> waiting = new ArrayList<>(snapshot.nodes());
        // Dependencies first, so the plan reads in the order it ran; the loop ends because each pass places at least one.
        while (!waiting.isEmpty()) {
            List<StoredNode> ready = waiting.stream()
                    .filter(n -> n.dependsOn().stream().allMatch(d -> placed.contains(d.value()) || waiting.stream().noneMatch(w -> w.id().equals(d))))
                    .toList();
            if (ready.isEmpty()) {
                ready = List.of(waiting.get(0));
            }
            for (StoredNode node : ready) {
                nodes.add(new NodeView(node.id().value(), node.description(), node.dependsOn().stream().map(NodeId::value).toList(),
                        node.highImpact(), node.state().name()));
                placed.add(node.id().value());
                waiting.remove(node);
            }
        }
        StoredAudit audit = storedAudit(stored.runId());
        return new RunDetail(stored.runId(), stored.scenario(), stored.status().name(), stored.reason(), stored.startedAt(),
                stored.finishedAt(), false, nodes, List.of(), List.of(), audit.records().size(), audit.chainValid(),
                audit.chainValid() == null || !audit.chainValid() ? null : MetricsCalculator.compute(audit.records()));
    }

    /** What a run's audit file yielded: its records, and whether the hash chain checked out (null when there is no file). */
    private record StoredAudit(List<AuditRecord> records, Boolean chainValid) { }

    /**
     * Reads the run's audit file. Opening the log verifies the whole hash chain, so a log that was edited is reported as
     * invalid and none of its records are presented as history.
     */
    private StoredAudit storedAudit(String runId) {
        Path file;
        try {
            file = runDirectory(runId).resolve("audit.jsonl");
        } catch (ApiException notOneOfOurs) {
            return new StoredAudit(List.of(), null);
        }
        if (!Files.isRegularFile(file)) {
            return new StoredAudit(List.of(), null);
        }
        try {
            return new StoredAudit(new FileAuditLog(file, clock).records(), Boolean.TRUE);
        } catch (AuditIntegrityException tampered) {
            LOG.error("Audit log of run {} failed verification: {}", runId, tampered.getMessage());
            return new StoredAudit(List.of(), Boolean.FALSE);
        }
    }

    private static String reason(ManagedRun run) {
        if (run.error != null) {
            return run.error;
        }
        return run.result == null ? "" : run.result.report().reason();
    }

    private static ApprovalView approvalView(ApprovalRequest request) {
        return new ApprovalView(request.nodeId().value(), request.requestedBy(), request.requestedAt(), request.planSummary(),
                request.proposed().stream().map(p -> new ProposedView(p.name(), p.content())).toList());
    }

    private static QuestionSetView questionView(ClarificationRequest request) {
        return new QuestionSetView(request.nodeId().value(), request.askedBy(), request.requestedAt(),
                request.questions().stream().map(q -> new QuestionView(q.id(), q.text(), q.context(), q.options())).toList());
    }

    private byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        random.nextBytes(bytes);
        return bytes;
    }

    /** On shutdown, unfinished runs are safe-stopped so the audit log ends cleanly rather than mid-air. */
    @PreDestroy
    void shutdown() {
        List<ManagedRun> active;
        synchronized (this) {
            active = runs.values().stream().filter(r -> !r.finished() && r.session != null).toList();
        }
        active.forEach(r -> r.session.control().stop("service shutting down", "orchestrator-api"));
        executor.shutdown();
    }
}
