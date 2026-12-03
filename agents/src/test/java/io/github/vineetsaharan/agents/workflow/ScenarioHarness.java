package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.model.ModelProvider;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.agents.workspace.WorkspaceScaffold;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.ApprovalBroker;
import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.ClarificationBroker;
import io.github.vineetsaharan.orchestrator.engine.ClarificationRequest;
import io.github.vineetsaharan.orchestrator.engine.EngineConfig;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.engine.Workflow;
import io.github.vineetsaharan.orchestrator.engine.WorkflowEngine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs a scenario end to end with a stand-in for the people involved: a reviewer who approves (or rejects chosen nodes once)
 * and an answerer who supplies the answers they are given. Everything shown to them is recorded for assertions. Production
 * code never approves or answers anything itself.
 */
final class ScenarioHarness implements AutoCloseable {

    static final String RUN = "run-scenario";
    static final int BASELINE_TESTS = 134;
    static final int CHANGED_TESTS = 165;

    final Path repo = RepositoryLocator.root();
    final Path baselineRoot = repo.resolve("scenarios/baseline");
    final Workspace workspace;
    final InMemoryArtifactStore store = new InMemoryArtifactStore(Clock.systemUTC());
    final FileAuditLog audit;
    final ApprovalBroker approvals = new ApprovalBroker(Clock.systemUTC());
    final ClarificationBroker clarifications = new ClarificationBroker(Clock.systemUTC());

    final List<ApprovalRequest> approvalRequests = new CopyOnWriteArrayList<>();
    final List<String> approvedNodes = new CopyOnWriteArrayList<>();
    final List<ClarificationRequest> questionsAsked = new CopyOnWriteArrayList<>();
    final Map<String, String> rejectOnce = new ConcurrentHashMap<>();
    Map<String, String> answers = Map.of();
    private volatile boolean running;
    private Thread humans;

    ScenarioHarness(Path temp) {
        this.workspace = new Workspace(temp.resolve("workspace"), temp.resolve("snapshots"));
        this.audit = new FileAuditLog(temp.resolve("audit.jsonl"), Clock.systemUTC());
        WorkspaceScaffold.install(workspace, repo);
        this.manifest = BaselineInstaller.install(workspace, baselineRoot);
    }

    private final String manifest;

    String baselineManifest() {
        return manifest;
    }

    String baselineContract() throws IOException {
        return Files.readString(baselineRoot.resolve("specs/shortener-api.yaml"), StandardCharsets.UTF_8);
    }

    /** A build stand-in that reports 134 tests on the baseline and 165 once the new tests are in the workspace. */
    BuildRunner fakeBuild() {
        return path -> {
            boolean changed = Files.exists(path.resolve(
                    "shortener-service/src/main/java/io/github/vineetsaharan/shortener/auth/RiskEngine.java"));
            int tests = changed ? CHANGED_TESTS : BASELINE_TESTS;
            return new BuildResult(true, 0, "[INFO] Tests run: " + tests + ", Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS",
                    Duration.ofSeconds(1));
        };
    }

    SdlcWorkflows.Resources resources(ModelProvider provider, BuildRunner build) {
        SdlcWorkflows.Resources r = BrownfieldWorkflows.resources(provider, workspace, build);
        return new SdlcWorkflows.Resources(r.provider(), r.workspace(), r.buildRunner(), r.policy(), Duration.ZERO);
    }

    RunReport run(Workflow workflow) {
        WorkflowEngine engine = new WorkflowEngine(RUN, workflow, store, audit, approvals, clarifications,
                new EngineConfig(200, Duration.ofSeconds(60)), Clock.systemUTC(), duration -> { });
        startHumans();
        return engine.execute();
    }

    private void startHumans() {
        running = true;
        humans = Thread.ofVirtual().start(() -> {
            while (running) {
                for (ClarificationRequest request : clarifications.pending(RUN)) {
                    try {
                        questionsAsked.add(request);
                        clarifications.answer(RUN, request.nodeId(), "test-person", answers);
                    } catch (IllegalStateException | IllegalArgumentException alreadyHandled) {
                        // withdrawn between listing and answering
                    }
                }
                for (ApprovalRequest request : approvals.pending(RUN)) {
                    try {
                        approvalRequests.add(request);
                        String node = request.nodeId().value();
                        String comment = rejectOnce.remove(node);
                        if (comment != null) {
                            approvals.reject(RUN, request.nodeId(), "test-reviewer", comment);
                        } else {
                            approvedNodes.add(node);
                            approvals.approve(RUN, request.nodeId(), "test-reviewer", "ok");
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

    List<String> auditTypes() {
        return audit.records().stream().map(AuditRecord::type).toList();
    }

    List<AuditRecord> auditOf(String type) {
        return audit.records().stream().filter(r -> r.type().equals(type)).toList();
    }

    /** The content of the latest version of a stored artifact. */
    String text(String name) {
        return store.latest(name).orElseThrow(() -> new AssertionError("no artifact " + name)).content();
    }

    @Override
    public void close() {
        running = false;
        if (humans != null) {
            humans.interrupt();
        }
    }
}
