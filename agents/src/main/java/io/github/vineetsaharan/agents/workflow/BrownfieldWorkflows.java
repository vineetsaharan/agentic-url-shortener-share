package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.agent.AgentDefinition;
import io.github.vineetsaharan.agents.agent.ModelAgent;
import io.github.vineetsaharan.agents.analysis.ChangeScopeGate;
import io.github.vineetsaharan.agents.analysis.CodebaseAnalyzer;
import io.github.vineetsaharan.agents.analysis.CodebaseModel;
import io.github.vineetsaharan.agents.analysis.ImpactAnalyzer;
import io.github.vineetsaharan.agents.analysis.ImpactReport;
import io.github.vineetsaharan.agents.model.ModelProvider;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.engine.Gate;
import io.github.vineetsaharan.orchestrator.engine.NodeAction;
import io.github.vineetsaharan.orchestrator.engine.NodeBinding;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.RetryPolicy;
import io.github.vineetsaharan.orchestrator.engine.Workflow;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import io.github.vineetsaharan.orchestrator.policy.PolicyEngine;
import io.github.vineetsaharan.orchestrator.policy.rules.RequiredArtifactsRule;
import io.github.vineetsaharan.orchestrator.util.Hashing;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.vineetsaharan.agents.workflow.SdlcWorkflows.API_CONTRACT;
import static io.github.vineetsaharan.agents.workflow.SdlcWorkflows.BUILD_REPORT;
import static io.github.vineetsaharan.agents.workflow.SdlcWorkflows.SOURCE_BASE;
import static io.github.vineetsaharan.agents.workflow.SdlcWorkflows.TEST_BASE;

/**
 * Changing a system that already exists. The shape differs from building one from nothing, and the differences are the
 * point:
 * <pre>
 * baseline-check ───────────────────────────────────────────────────┐ (proves the starting point is green)
 * change-intake ─▶ impact-analysis ─▶ change-design [approval] ─┬▶ contract-update ─┬▶ impl-auth-risk ─┐
 *                                                               └▶ impl-schema ─────┘▶ test-update ────┤
 *                                                                                                       ▼
 *                           apply-changes ─▶ regression-build ─▶ docs-update ─▶ release-readiness [approval]
 * </pre>
 * Every change step is held to the scope the impact analysis predicted; the contract changes before the code;
 * and the release is gated on the same tests having passed before and after, with none dropped.
 */
public final class BrownfieldWorkflows {

    public static final String CHANGE_REQUEST = "change-request";
    public static final String CHANGE_SPEC = "change-spec";
    public static final String BASELINE_MANIFEST = "baseline-manifest";
    public static final String IMPACT_REPORT = ChangeScopeGate.IMPACT_REPORT;
    public static final String CHANGE_DESIGN = "change-design";
    public static final String CHANGE_MANIFEST = "change-manifest";
    public static final String UPDATED_CONTRACT = "specs/shortener-api.yaml";
    public static final String BASE_PACKAGE = "io.github.vineetsaharan.shortener";

    private static final String PKG = BASE_PACKAGE.replace('.', '/') + "/";

    /** What each change agent may write. These sit inside the scope the impact analysis predicts for the login change. */
    public static final List<String> CONTRACT_WRITES = List.of(UPDATED_CONTRACT);
    public static final List<String> SCHEMA_WRITES = List.of("shortener-service/src/main/resources/db/migration/");
    public static final List<String> RISK_WRITES = List.of(SOURCE_BASE + "auth/", SOURCE_BASE + "common/ShortenerProperties.java",
            "shortener-service/src/main/resources/application.yml");
    public static final List<String> TEST_WRITES = List.of(TEST_BASE + "java/" + PKG + "auth/", TEST_BASE + "java/" + PKG + "support/",
            TEST_BASE + "resources/", "docs/change-test-plan.md");

    /** The contract lives outside the module, so a brownfield change may also write there. */
    public static final Set<String> PATH_PREFIXES = Set.of("shortener-service/", "docs/", "specs/");

    private BrownfieldWorkflows() {
    }

    /** A node to add to a plan: its place in the graph and how it runs. */
    public record Planned(NodeSpec spec, NodeBinding binding) { }

    public static SdlcWorkflows.Resources resources(ModelProvider provider, Workspace workspace, BuildRunner buildRunner) {
        return new SdlcWorkflows.Resources(provider, workspace, buildRunner,
                PolicyEngine.standard(PATH_PREFIXES, SdlcWorkflows.ALLOWED_DEPENDENCY_GROUPS), Duration.ofSeconds(1));
    }

    /** The human-provided starting facts. The baseline manifest lets every later artifact cite what it changed from. */
    public static void seedInputs(ArtifactStore store, String changeRequest, String apiContract, String baselineManifest) {
        NodeId intake = NodeId.of("intake");
        store.put(CHANGE_REQUEST, changeRequest, "human", intake, List.of(), "the requested change");
        store.put(API_CONTRACT, apiContract, "human", intake, List.of(), "API contract before the change");
        store.put(BASELINE_MANIFEST, baselineManifest, "orchestrator", intake, List.of(), "the system as it was when the change started");
    }

    // ------------------------------------------------------------------ the standalone workflow

    public static Workflow standalone(SdlcWorkflows.Resources r) {
        Planned intake = planned("change-intake", "Normalise the change and what must keep working", false, Set.of(),
                agent(r, "change-intake", new AgentDefinition("change-analyst", "change-analyst",
                        "Normalise the change request and state what must not change.",
                        List.of(CHANGE_REQUEST, API_CONTRACT), List.of(CHANGE_SPEC))));
        List<Planned> all = new ArrayList<>(List.of(intake));
        all.addAll(tail(r, CHANGE_REQUEST, Set.of(NodeId.of("change-intake"))));
        WorkflowGraph.Builder graph = WorkflowGraph.builder();
        all.forEach(p -> graph.node(p.spec()));
        return new Workflow(graph.build(), all.stream().map(Planned::binding).toList());
    }

    // ------------------------------------------------------------------ the part after the change is understood

    /**
     * Everything from impact analysis to release. Used on its own after {@code change-intake}, and as the plan that a
     * clarified request grows into (see {@link AmbiguousWorkflows}).
     *
     * @param changeTextArtifact the artifact holding the change statement to analyse
     * @param entry              the nodes the first steps wait for
     */
    public static List<Planned> tail(SdlcWorkflows.Resources r, String changeTextArtifact, Set<NodeId> entry) {
        AtomicReference<String> beforeChange = new AtomicReference<>();
        List<Planned> plan = new ArrayList<>();

        plan.add(planned("baseline-check", "Build and test the system before touching it", false, entry,
                NodeBinding.builder("baseline-check", buildAction(r, RegressionGate.BASELINE_REPORT, BASELINE_MANIFEST))
                        .actor("build-runner").retry(RetryPolicy.exponential(2, r.retryBackoff())).build()));

        plan.add(planned("impact-analysis", "Find what the change touches and what it must not", false, entry,
                NodeBinding.builder("impact-analysis", impactAction(r, changeTextArtifact)).actor("impact-analyzer").build()));

        plan.add(planned("change-design", "Design the smallest sufficient change", true, union(entry, "impact-analysis"),
                agent(r, "change-design", new AgentDefinition("architect-change", "change-architect",
                        "Design the change inside the analysed scope.",
                        List.of(CHANGE_SPEC, IMPACT_REPORT, API_CONTRACT), List.of(CHANGE_DESIGN)))));

        plan.add(planned("contract-update", "Update the API contract first", false, Set.of(NodeId.of("change-design")),
                scoped(r, "contract-update", new AgentDefinition("contract-editor", "contract-editor",
                        "Update the contract for the approved change, backward compatibly.",
                        List.of(CHANGE_DESIGN, API_CONTRACT), CONTRACT_WRITES))));

        plan.add(planned("impl-schema", "Schema migration for the change", false, Set.of(NodeId.of("change-design")),
                scoped(r, "impl-schema", new AgentDefinition("implementer-schema", "change-implementer",
                        "Add the forward-only schema migration the design calls for.",
                        List.of(CHANGE_DESIGN, IMPACT_REPORT, API_CONTRACT), SCHEMA_WRITES))));

        plan.add(planned("impl-auth-risk", "Implement the change in the affected feature", true,
                Set.of(NodeId.of("contract-update"), NodeId.of("impl-schema")),
                scoped(r, "impl-auth-risk", new AgentDefinition("implementer-risk", "change-implementer",
                        "Implement the change inside the feature package, following the updated contract.",
                        List.of(CHANGE_DESIGN, IMPACT_REPORT, UPDATED_CONTRACT), RISK_WRITES))));

        plan.add(planned("test-update", "Add tests; keep every existing test", false, Set.of(NodeId.of("contract-update")),
                scoped(r, "test-update", new AgentDefinition("test-engineer-change", "change-tester",
                        "Add tests for the change and a plan for catching regressions.",
                        List.of(CHANGE_SPEC, CHANGE_DESIGN, IMPACT_REPORT, UPDATED_CONTRACT), TEST_WRITES))));

        plan.add(planned("apply-changes", "Apply the change to the existing code", false,
                Set.of(NodeId.of("impl-auth-risk"), NodeId.of("test-update"), NodeId.of("impl-schema"),
                        NodeId.of("contract-update"), NodeId.of("baseline-check")),
                NodeBinding.builder("apply-changes", applyAction(r, beforeChange)).actor("orchestrator")
                        .rollback(context -> restore(r, beforeChange)).build()));

        plan.add(planned("regression-build", "Build and run every test, old and new", false, Set.of(NodeId.of("apply-changes")),
                NodeBinding.builder("regression-build", buildAction(r, BUILD_REPORT, CHANGE_MANIFEST)).actor("build-runner")
                        .retry(RetryPolicy.exponential(2, r.retryBackoff()))
                        .rollback(context -> restore(r, beforeChange))
                        .safeToRerun() // only writes ignored build output; the rollback undoes the apply, not this node's own work
                        .build()));

        plan.add(planned("docs-update", "Summarise what changed for operators", false,
                Set.of(NodeId.of("apply-changes"), NodeId.of("change-design")),
                agent(r, "docs-update", new AgentDefinition("doc-writer-change", "change-writer",
                        "Document what changed.", List.of(CHANGE_DESIGN, IMPACT_REPORT, CHANGE_MANIFEST),
                        List.of("docs/change-summary.md")))));

        Gate evidence = new PolicyEngine(List.of(new RequiredArtifactsRule(Set.of(
                CHANGE_MANIFEST, IMPACT_REPORT, RegressionGate.BASELINE_REPORT, BUILD_REPORT, "docs/change-summary.md",
                "docs/change-test-plan.md")))).asGate("release-evidence");
        plan.add(planned("release-readiness", "Evidence-based release assessment", true,
                Set.of(NodeId.of("regression-build"), NodeId.of("docs-update")),
                NodeBinding.builder("release-readiness", new ModelAgent(new AgentDefinition("release-manager-change",
                                "change-release-manager", "Assess release readiness for the change from the evidence.",
                                List.of(RegressionGate.BASELINE_REPORT, BUILD_REPORT, CHANGE_MANIFEST, IMPACT_REPORT),
                                List.of("docs/change-release-readiness.md")), r.provider()))
                        .actor("release-manager-change").retry(RetryPolicy.exponential(3, r.retryBackoff()))
                        .exitGate(evidence).exitGate(RegressionGate.create()).exitGate(r.policy().asGate("policy")).build()));
        return plan;
    }

    // ------------------------------------------------------------------ building blocks

    private static Planned planned(String id, String description, boolean highImpact, Set<NodeId> dependsOn, NodeBinding binding) {
        return new Planned(new NodeSpec(NodeId.of(id), description, dependsOn, highImpact), binding);
    }

    private static Set<NodeId> union(Set<NodeId> first, String... more) {
        Set<NodeId> all = new LinkedHashSet<>(first);
        for (String id : more) {
            all.add(NodeId.of(id));
        }
        return all;
    }

    private static NodeBinding agent(SdlcWorkflows.Resources r, String nodeId, AgentDefinition definition) {
        return NodeBinding.builder(nodeId, new ModelAgent(definition, r.provider())).actor(definition.role())
                .retry(RetryPolicy.exponential(3, r.retryBackoff())).exitGate(r.policy().asGate("policy")).build();
    }

    /** An agent step held to the scope the impact analysis predicted, as well as to the policy guardrails. */
    private static NodeBinding scoped(SdlcWorkflows.Resources r, String nodeId, AgentDefinition definition) {
        return NodeBinding.builder(nodeId, new ModelAgent(definition, r.provider())).actor(definition.role())
                .retry(RetryPolicy.exponential(3, r.retryBackoff()))
                .exitGate(ChangeScopeGate.create()).exitGate(r.policy().asGate("policy")).build();
    }

    private static NodeAction impactAction(SdlcWorkflows.Resources r, String changeTextArtifact) {
        return context -> {
            ArtifactVersion request = context.artifacts().latest(changeTextArtifact)
                    .orElseThrow(() -> new IllegalStateException("No change statement '" + changeTextArtifact + "' to analyse"));
            ArtifactVersion contract = context.artifacts().latest(API_CONTRACT).orElseThrow();
            ArtifactVersion baseline = context.artifacts().latest(BASELINE_MANIFEST).orElseThrow();
            CodebaseModel model = new CodebaseAnalyzer().analyze(r.workspace().root());
            ImpactReport report = new ImpactAnalyzer(BASE_PACKAGE).analyze(model, changeStatement(request.content()), contract.content());
            return List.of(new ProducedArtifact(IMPACT_REPORT, report.toMarkdown(),
                    List.of(request.ref(), contract.ref(), baseline.ref()),
                    "analysed " + model.classes().size() + " types in the existing code"));
        };
    }

    /** The statement of the change itself: a line starting "Change:" if there is one, otherwise the whole text. */
    static String changeStatement(String text) {
        for (String line : text.split("\\R")) {
            if (line.startsWith("Change:")) {
                return line.substring("Change:".length()).strip();
            }
        }
        return text.strip();
    }

    /** Builds and tests the workspace in its current state, recording the result as {@code reportName}. */
    private static NodeAction buildAction(SdlcWorkflows.Resources r, String reportName, String basisArtifact) {
        return context -> {
            ArtifactVersion basis = context.artifacts().latest(basisArtifact)
                    .orElseThrow(() -> new IllegalStateException("Nothing to build from: no '" + basisArtifact + "'"));
            BuildResult result = r.buildRunner().run(r.workspace().root());
            if (!result.success()) {
                throw new IllegalStateException(reportName + ": build failed (exit " + result.exitCode() + "): "
                        + result.output().lines().skip(Math.max(0, result.output().lines().count() - 15))
                        .reduce((a, b) -> a + "\n" + b).orElse(""));
            }
            String report = "# Build report\n\nresult: SUCCESS\nexit code: " + result.exitCode()
                    + "\nduration: " + result.duration() + "\n\n" + result.output();
            return List.of(new ProducedArtifact(reportName, report, List.of(basis.ref()), "build and tests passed"));
        };
    }

    /** Overlays every accepted file artifact onto the existing code and records exactly what was added and modified. */
    private static NodeAction applyAction(SdlcWorkflows.Resources r, AtomicReference<String> snapshotId) {
        return context -> {
            snapshotId.set(r.workspace().snapshot());
            ArtifactVersion baseline = context.artifacts().latest(BASELINE_MANIFEST).orElseThrow();
            List<ArtifactRef> written = new ArrayList<>(List.of(baseline.ref()));
            StringBuilder rows = new StringBuilder();
            int added = 0;
            int modified = 0;
            int resubmitted = 0;
            for (String name : context.artifacts().names()) {
                if (!name.contains("/") || PATH_PREFIXES.stream().noneMatch(name::startsWith)) {
                    continue;
                }
                ArtifactVersion version = context.artifacts().latest(name).orElseThrow();
                var existing = r.workspace().read(name).map(text -> text.replace("\r\n", "\n"));
                String before = existing.map(text -> Hashing.sha256Hex(text).substring(0, 12)).orElse("-");
                String status;
                if (existing.isEmpty()) {
                    status = "ADDED";
                    added++;
                } else if (existing.get().equals(version.content())) {
                    status = "UNCHANGED (resubmitted)";
                    resubmitted++;
                } else {
                    status = "MODIFIED";
                    modified++;
                }
                r.workspace().write(name, version.content());
                written.add(version.ref());
                rows.append("| ").append(name).append(" | ").append(status).append(" | ").append(before).append(" | ")
                        .append(version.contentHash(), 0, 12).append(" |\n");
            }
            if (added + modified == 0) {
                throw new IllegalStateException("The change produced no file differences to apply");
            }
            long baselineFiles = baseline.content().lines().filter(line -> line.startsWith("- ")).count();
            String manifest = "# Change manifest\n\n| File | Status | Before | After |\n|---|---|---|---|\n" + rows
                    + "\nAdded: " + added + "\nModified: " + modified + "\nResubmitted unchanged: " + resubmitted
                    + "\nUntouched baseline files: " + (baselineFiles - modified - resubmitted) + " of " + baselineFiles + "\n";
            return List.of(new ProducedArtifact(CHANGE_MANIFEST, manifest, written,
                    "applied " + (added + modified) + " file changes to " + baselineFiles + " existing files"));
        };
    }

    private static void restore(SdlcWorkflows.Resources r, AtomicReference<String> snapshotId) {
        String id = snapshotId.get();
        if (id != null) {
            r.workspace().restore(id);
        }
    }
}
