package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.model.ModelProvider;
import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.workflow.AmbiguousReplay;
import io.github.vineetsaharan.agents.workflow.AmbiguousWorkflows;
import io.github.vineetsaharan.agents.workflow.BaselineInstaller;
import io.github.vineetsaharan.agents.workflow.BrownfieldReplay;
import io.github.vineetsaharan.agents.workflow.BrownfieldWorkflows;
import io.github.vineetsaharan.agents.workflow.GreenfieldReplay;
import io.github.vineetsaharan.agents.workflow.SdlcWorkflows;
import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.agents.workspace.WorkspaceScaffold;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.ChainVerification;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.ClarificationBroker;
import io.github.vineetsaharan.orchestrator.engine.EngineConfig;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import io.github.vineetsaharan.orchestrator.engine.ResumeSummary;
import io.github.vineetsaharan.orchestrator.engine.Workflow;
import io.github.vineetsaharan.orchestrator.engine.WorkflowEngine;
import io.github.vineetsaharan.orchestrator.metrics.MetricsCalculator;
import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.persistence.StoredNode;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import io.github.vineetsaharan.orchestrator.persistence.JournalingArtifactStore;
import io.github.vineetsaharan.orchestrator.persistence.JournalingTransitionListener;
import io.github.vineetsaharan.orchestrator.persistence.RunJournal;
import io.github.vineetsaharan.orchestrator.persistence.RunSnapshot;
import io.github.vineetsaharan.orchestrator.persistence.StoredRunStatus;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;

/**
 * Runs the scenarios end to end: the recorded agents go through the real engine, gates and approvals, whatever they produce
 * is built in a sandbox, and the audit log and report are written into a run directory. Scenario-specific work is only
 * preparation (workspace, inputs, agents, starting workflow); one shared path executes and reports them all.
 */
public final class DemoRunner {

    public record Result(RunReport report, Path runDirectory, Path reportFile, Path auditFile,
                         ReliabilityMetrics metrics, ChainVerification verification) { }

    /** Everything a scenario needs before the engine starts. */
    private record Prepared(Workflow workflow, InMemoryArtifactStore store, Workspace workspace, String intro) { }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final PrintStream out;
    private final Function<Workspace, BuildRunner> buildRunnerFactory;
    private final Clock clock;
    private final Sleeper sleeper;
    /** Where progress is recorded so a restarted process can resume the run; null for a run that is not persisted. */
    private final RunJournal journal;

    public DemoRunner(PrintStream out, Function<Workspace, BuildRunner> buildRunnerFactory, Clock clock, Sleeper sleeper) {
        this(out, buildRunnerFactory, clock, sleeper, null);
    }

    /**
     * With a journal, every node transition and artifact version is recorded as it happens. The caller registers the run
     * (its id is the run directory's name) before starting it and decides what a failed run means for its record.
     */
    public DemoRunner(PrintStream out, Function<Workspace, BuildRunner> buildRunnerFactory, Clock clock, Sleeper sleeper,
                      RunJournal journal) {
        this.out = out;
        this.buildRunnerFactory = buildRunnerFactory;
        this.clock = clock;
        this.sleeper = sleeper;
        this.journal = journal;
    }

    // ------------------------------------------------------------------ scenarios

    public Result runGreenfield(Path repositoryRoot, Path runDirectory, Reviewer reviewer, Duration approvalTimeout) {
        Workspace workspace = workspace(runDirectory);
        WorkspaceScaffold.install(workspace, repositoryRoot);
        InMemoryArtifactStore store = new InMemoryArtifactStore(clock);
        // Greenfield builds the frozen v1 product; the live tree has moved on (see the brownfield scenario).
        Path baseline = baseline(repositoryRoot);
        SdlcWorkflows.seedInputs(store, GreenfieldReplay.requirementBrief(), read(baseline.resolve("specs/shortener-api.yaml")));
        SdlcWorkflows.Resources resources = SdlcWorkflows.Resources.standard(
                GreenfieldReplay.provider(baseline), workspace, buildRunnerFactory.apply(workspace));
        return execute(runDirectory, new Prepared(SdlcWorkflows.greenfield(resources), store, workspace,
                "Greenfield: requirements -> design -> parallel implementation -> assemble -> build -> docs -> release"),
                reviewer, approvalTimeout);
    }

    public Result runBrownfield(Path repositoryRoot, Path runDirectory, Reviewer reviewer, Duration approvalTimeout) {
        Prepared prepared = prepareChange(repositoryRoot, runDirectory, BrownfieldReplay.changeRequest(),
                BrownfieldReplay.provider(baseline(repositoryRoot), repositoryRoot), false);
        return execute(runDirectory, prepared, reviewer, approvalTimeout);
    }

    public Result runAmbiguous(Path repositoryRoot, Path runDirectory, String request, Reviewer reviewer, Duration approvalTimeout) {
        Prepared prepared = prepareChange(repositoryRoot, runDirectory, request,
                AmbiguousReplay.provider(baseline(repositoryRoot), repositoryRoot), true);
        return execute(runDirectory, prepared, reviewer, approvalTimeout);
    }

    /** The existing system is installed into the workspace first, the way a developer checks out a repository. */
    private Prepared prepareChange(Path repositoryRoot, Path runDirectory, String request, ModelProvider provider, boolean ambiguous) {
        Workspace workspace = workspace(runDirectory);
        WorkspaceScaffold.install(workspace, repositoryRoot);
        Path baseline = baseline(repositoryRoot);
        String manifest = BaselineInstaller.install(workspace, baseline);
        InMemoryArtifactStore store = new InMemoryArtifactStore(clock);
        String contract = read(baseline.resolve("specs/shortener-api.yaml"));
        SdlcWorkflows.Resources resources = BrownfieldWorkflows.resources(provider, workspace, buildRunnerFactory.apply(workspace));
        if (ambiguous) {
            AmbiguousWorkflows.seedInputs(store, request, contract, manifest);
            return new Prepared(AmbiguousWorkflows.create(resources), store, workspace,
                    "Ambiguous request: analyse -> ask a person if vague -> decide the plan -> the plan grows -> change -> release");
        }
        BrownfieldWorkflows.seedInputs(store, request, contract, manifest);
        return new Prepared(BrownfieldWorkflows.standalone(resources), store, workspace,
                "Brownfield: prove the baseline -> analyse impact -> design -> contract -> schema/code/tests -> apply -> regression -> release");
    }

    // ------------------------------------------------------------------ the shared run

    private Result execute(Path runDirectory, Prepared prepared, Reviewer reviewer, Duration approvalTimeout) {
        return execute(runDirectory, prepared, reviewer, approvalTimeout, null);
    }

    /**
     * Continues a run that was interrupted or safe-stopped, from what its journal and audit log hold. The workspace is
     * left exactly as the dead process left it (it is not reinstalled), finished nodes are not run again, and the audit
     * log is reopened and verified before anything is appended. Throws
     * {@link io.github.vineetsaharan.orchestrator.engine.ResumeRefusedException} when resuming would mean guessing.
     *
     * @param scenario one of greenfield, brownfield, ambiguous, as recorded when the run started
     */
    public Result resume(String scenario, Path repositoryRoot, Path runDirectory, RunSnapshot snapshot, Reviewer reviewer,
                         Duration approvalTimeout) {
        if (journal == null) {
            throw new IllegalStateException("Resuming needs a journal");
        }
        InMemoryArtifactStore store = new InMemoryArtifactStore(clock);
        store.restore(snapshot.artifacts());
        Workspace workspace = workspace(runDirectory);
        Path baseline = baseline(repositoryRoot);
        Prepared prepared = switch (scenario) {
            case "greenfield" -> new Prepared(SdlcWorkflows.greenfield(SdlcWorkflows.Resources.standard(
                    GreenfieldReplay.provider(baseline), workspace, buildRunnerFactory.apply(workspace))),
                    store, workspace, "Greenfield, resumed");
            case "brownfield" -> new Prepared(BrownfieldWorkflows.standalone(BrownfieldWorkflows.resources(
                    BrownfieldReplay.provider(baseline, repositoryRoot), workspace, buildRunnerFactory.apply(workspace))),
                    store, workspace, "Brownfield, resumed");
            case "ambiguous" -> new Prepared(AmbiguousWorkflows.create(BrownfieldWorkflows.resources(
                    AmbiguousReplay.provider(baseline, repositoryRoot), workspace, buildRunnerFactory.apply(workspace))),
                    store, workspace, "Ambiguous request, resumed");
            default -> throw new IllegalArgumentException("Unknown scenario: " + scenario);
        };
        return execute(runDirectory, prepared, reviewer, approvalTimeout, snapshot);
    }

    private Result execute(Path runDirectory, Prepared prepared, Reviewer reviewer, Duration approvalTimeout,
                           RunSnapshot resumeFrom) {
        String runId = runDirectory.getFileName().toString();
        Path auditFile = runDirectory.resolve("audit.jsonl");
        Path reportFile = runDirectory.resolve("report.md");

        FileAuditLog audit = new FileAuditLog(auditFile, clock);
        ApprovalBroker approvals = new ApprovalBroker(clock);
        ClarificationBroker clarifications = new ClarificationBroker(clock);
        ArtifactStore engineStore = prepared.store();
        if (journal != null) {
            if (resumeFrom == null) {
                // Inputs were seeded before the engine existed; record them so a resume starts from the same facts.
                for (String name : prepared.store().names()) {
                    prepared.store().history(name).forEach(version -> journal.artifact(runId, version));
                }
            }
            engineStore = new JournalingArtifactStore(prepared.store(), journal, runId);
        }
        WorkflowEngine engine = new WorkflowEngine(runId, prepared.workflow(), engineStore, audit, approvals, clarifications,
                new EngineConfig(200, approvalTimeout), clock, sleeper);
        if (journal != null) {
            engine.run().addListener(new JournalingTransitionListener(journal, engine.run()));
            if (resumeFrom == null) {
                // The whole plan, so a run that dies early can still be drawn with the steps it had not reached.
                for (NodeId id : engine.run().graph().topologicalOrder()) {
                    NodeSpec spec = engine.run().graph().node(id);
                    journal.nodeState(runId, new StoredNode(id, spec.description(), spec.dependsOn().stream().sorted().toList(),
                            spec.highImpact(), NodeState.PENDING, "planned", clock.instant()));
                }
            }
        }
        if (resumeFrom != null) {
            ResumeSummary summary = engine.resume(resumeFrom.states());
            out.println("Resuming " + runId + ": " + summary.kept().size() + " finished node(s) kept, "
                    + summary.rerun().size() + " to run again");
        }

        engine.run().addListener(event -> out.println(TIME.format(event.at()) + "  " + pad(event.nodeId().value(), 18)
                + pad(event.from() + " -> " + event.to(), 34) + shorten(event.reason())));

        out.println("Run " + runId + " - output in " + runDirectory);
        out.println(prepared.intro());
        out.println();

        Thread hook = new Thread(() -> engine.stop("interrupted (Ctrl-C)", "console"));
        Runtime.getRuntime().addShutdownHook(hook);
        RunReport report;
        try {
            reviewer.attach(new Reviewer.Session(runId, approvals, clarifications, audit, engine::stop, out, engine.run()));
            report = engine.execute();
        } finally {
            reviewer.close();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException shuttingDown) {
                // the JVM is already exiting
            }
        }

        writeDocuments(prepared.store(), runDirectory.resolve("artifacts"));
        ChainVerification verification = audit.verify();
        ReliabilityMetrics metrics = MetricsCalculator.compute(audit.records());
        write(reportFile, RunSummaryWriter.render(report, engine.run().graph(), prepared.store(), audit.records(),
                metrics, verification, audit.headHash()));
        if (journal != null) {
            journal.finish(runId, switch (report.status()) {
                case SUCCEEDED -> StoredRunStatus.SUCCEEDED;
                case FAILED -> StoredRunStatus.FAILED;
                case STOPPED -> StoredRunStatus.STOPPED;
            }, report.reason(), report.finishedAt());
        }

        out.println();
        out.println("Result: " + report.status() + (report.reason().isBlank() ? "" : " - " + report.reason()));
        out.println("Audit trail: " + audit.records().size() + " entries, hash chain " + (verification.valid() ? "verified" : "BROKEN"));
        out.println("Report:    " + reportFile);
        out.println("Workspace: " + runDirectory.resolve("workspace"));
        out.println("Audit log: " + auditFile);
        return new Result(report, runDirectory, reportFile, auditFile, metrics, verification);
    }

    // ------------------------------------------------------------------ helpers

    private static Workspace workspace(Path runDirectory) {
        return new Workspace(runDirectory.resolve("workspace"), runDirectory.resolve("snapshots"));
    }

    private static Path baseline(Path repositoryRoot) {
        return repositoryRoot.resolve("scenarios/baseline");
    }

    /** Writes the latest version of every document and record (not the generated code, which is in the workspace). */
    private static void writeDocuments(InMemoryArtifactStore store, Path directory) {
        Path root = directory.toAbsolutePath().normalize();
        for (String name : store.names()) {
            if (RunSummaryWriter.isGeneratedFile(name)) {
                continue;
            }
            Path target = root.resolve(name).normalize();
            if (!target.startsWith(root)) {
                throw new IllegalStateException("Artifact name escapes the artifacts folder: " + name);
            }
            try {
                Files.createDirectories(target.getParent());
                String extension = name.contains(".") ? "" : name.equals(SdlcWorkflows.API_CONTRACT) ? ".yaml" : ".md";
                Files.writeString(Path.of(target + extension), store.latest(name).orElseThrow().content(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot write artifact " + name, e);
            }
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    private static void write(Path file, String content) {
        try {
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    private static String pad(String text, int width) {
        return text.length() >= width ? text + " " : text + " ".repeat(width - text.length());
    }

    private static String shorten(String text) {
        String single = text == null ? "" : text.replace('\n', ' ');
        return single.length() > 90 ? single.substring(0, 87) + "..." : single;
    }
}
