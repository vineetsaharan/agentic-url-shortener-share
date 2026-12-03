package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.agent.AgentDefinition;
import io.github.vineetsaharan.agents.agent.ModelAgent;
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
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import io.github.vineetsaharan.orchestrator.policy.PolicyEngine;
import io.github.vineetsaharan.orchestrator.policy.rules.RequiredArtifactsRule;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The SDLC workflow definitions. The graph says what depends on what; the bindings say who does each step, what
 * they may write, which checks surround it and how a failure is undone.
 *
 * <p>Greenfield shape:
 * <pre>
 * requirements ─▶ design [approval] ─┬▶ impl-core ──────┐
 *                                    ├▶ impl-analytics ─┤
 *                                    ├▶ impl-auth [high-impact] ─┤▶ assemble ─┬▶ build-and-test ─┐
 *                                    └▶ test-design ────┘            └▶ docs ───────────┴▶ release-readiness [approval]
 * </pre>
 */
public final class SdlcWorkflows {

    public static final String BRIEF = "requirement-brief";
    public static final String API_CONTRACT = "api-contract";
    public static final String MANIFEST = "assembly-manifest";
    public static final String BUILD_REPORT = "build-report";

    public static final String SOURCE_BASE = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/";
    public static final String TEST_BASE = "shortener-service/src/test/";

    /**
     * What each implementation agent may write. One definition, used by the workflow and by the replay, so the
     * boundaries cannot drift apart. An entry ending in "/" is a path prefix; anything else is an exact name.
     */
    public static final List<String> CORE_WRITES = List.of(
            SOURCE_BASE + "ShortenerApplication.java", SOURCE_BASE + "url/", SOURCE_BASE + "common/",
            "shortener-service/src/main/resources/", "shortener-service/pom.xml");
    public static final List<String> ANALYTICS_WRITES = List.of(SOURCE_BASE + "analytics/");
    public static final List<String> AUTH_WRITES = List.of(SOURCE_BASE + "auth/");
    public static final List<String> TEST_WRITES = List.of("docs/test-plan.md", TEST_BASE);

    /** Locations any generated file may live in; the policy engine blocks everything else. */
    public static final Set<String> ALLOWED_PATH_PREFIXES = Set.of("shortener-service/", "docs/");

    /**
     * Dependency groups a generated build file may use. {@code org.testcontainers} was added when the shortener's tests started to run
     * against a real PostgreSQL; the rule checks groups and not scopes, so it also permits that group outside test scope.
     */
    public static final Set<String> ALLOWED_DEPENDENCY_GROUPS = Set.of(
            "org.springframework", "com.fasterxml.jackson", "org.junit", "org.assertj", "org.mockito",
            "org.postgresql", "com.h2database", "io.micrometer", "org.flywaydb", "com.github.ben-manes.caffeine",
            "jakarta.", "org.hibernate", "io.jsonwebtoken", "org.testcontainers");

    private SdlcWorkflows() {
    }

    /** Everything the workflow needs from the outside world. */
    public record Resources(ModelProvider provider, Workspace workspace, BuildRunner buildRunner,
                            PolicyEngine policy, Duration retryBackoff) {

        public static Resources standard(ModelProvider provider, Workspace workspace, BuildRunner buildRunner) {
            return new Resources(provider, workspace, buildRunner,
                    PolicyEngine.standard(ALLOWED_PATH_PREFIXES, ALLOWED_DEPENDENCY_GROUPS), Duration.ofSeconds(1));
        }
    }

    /** Puts the human-provided inputs into the store so agents can read them and lineage can trace back to them. */
    public static void seedInputs(ArtifactStore store, String requirementBrief, String apiContract) {
        NodeId intake = NodeId.of("intake");
        store.put(BRIEF, requirementBrief, "human", intake, List.of(), "original requirement");
        store.put(API_CONTRACT, apiContract, "human", intake, List.of(), "API contract (source of truth)");
    }

    public static WorkflowGraph greenfieldGraph() {
        return WorkflowGraph.builder()
                .node("requirements", "Interpret the brief, surface ambiguity", false)
                .node("design", "Architecture and task breakdown", true, "requirements")
                .node("impl-core", "Create, alias, expiry, redirect", false, "design")
                .node("impl-analytics", "Click recording and analytics", false, "design")
                .node("impl-auth", "Accounts, login, ownership", true, "design")
                .node("test-design", "Test plan and automated tests", false, "design")
                .node("assemble", "Materialise artifacts into the workspace", false,
                        "impl-core", "impl-analytics", "impl-auth", "test-design")
                .node("build-and-test", "Build and run the tests", false, "assemble")
                .node("docs", "Architecture and runbook", false, "design", "assemble")
                .node("release-readiness", "Evidence-based release assessment", true, "build-and-test", "docs")
                .build();
    }

    public static Workflow greenfield(Resources r) {
        AtomicReference<String> baseline = new AtomicReference<>();
        List<NodeBinding> nodes = new ArrayList<>();

        nodes.add(agent(r, "requirements", new AgentDefinition("requirements-analyst", "requirements-analyst",
                "Normalise the brief into an engineering problem statement.",
                List.of(BRIEF, API_CONTRACT), List.of("requirements-spec"))));

        nodes.add(agent(r, "design", new AgentDefinition("architect", "architect",
                "Design the service and break the work into independent packages.",
                List.of("requirements-spec", API_CONTRACT), List.of("design-doc"))));

        nodes.add(agent(r, "impl-core", new AgentDefinition("implementer-core", "implementer",
                "Implement URL creation, custom alias, expiry and redirect.",
                List.of("design-doc", API_CONTRACT), CORE_WRITES)));

        nodes.add(agent(r, "impl-analytics", new AgentDefinition("implementer-analytics", "implementer",
                "Implement asynchronous click recording and the analytics endpoint.",
                List.of("design-doc", API_CONTRACT), ANALYTICS_WRITES)));

        nodes.add(agent(r, "impl-auth", new AgentDefinition("implementer-auth", "implementer",
                "Implement registration, login with short-lived tokens, and link ownership.",
                List.of("design-doc", API_CONTRACT), AUTH_WRITES)));

        nodes.add(agent(r, "test-design", new AgentDefinition("test-engineer", "test-engineer",
                "Write the test plan and automated tests from requirements and contract.",
                List.of("requirements-spec", "design-doc", API_CONTRACT), TEST_WRITES)));

        nodes.add(NodeBinding.builder("assemble", assemble(r, baseline))
                .actor("orchestrator")
                .rollback(context -> restore(r, baseline))
                .build());

        nodes.add(NodeBinding.builder("build-and-test", buildAndTest(r))
                .actor("build-runner")
                .retry(RetryPolicy.exponential(2, r.retryBackoff()))
                .rollback(context -> restore(r, baseline))
                .safeToRerun() // only writes ignored build output; the rollback undoes the assembly, not this node's own work
                .build());

        nodes.add(agent(r, "docs", new AgentDefinition("doc-writer", "doc-writer",
                "Document what was built.",
                List.of("design-doc", MANIFEST), List.of("docs/architecture.md", "docs/runbook.md"))));

        Gate evidence = new PolicyEngine(List.of(new RequiredArtifactsRule(Set.of(
                "docs/architecture.md", "docs/runbook.md", "docs/test-plan.md", BUILD_REPORT))))
                .asGate("release-evidence");
        nodes.add(NodeBinding.builder("release-readiness", new ModelAgent(new AgentDefinition("release-manager",
                        "release-manager", "Assess release readiness from the evidence.",
                        List.of(BUILD_REPORT, "design-doc", "docs/architecture.md", "docs/runbook.md"),
                        List.of("docs/release-readiness.md")), r.provider()))
                .actor("release-manager")
                .retry(RetryPolicy.exponential(3, r.retryBackoff()))
                .exitGate(evidence)
                .exitGate(r.policy().asGate("policy"))
                .build());

        return new Workflow(greenfieldGraph(), nodes);
    }

    // ------------------------------------------------------------------ node helpers

    private static NodeBinding agent(Resources r, String nodeId, AgentDefinition definition) {
        return NodeBinding.builder(nodeId, new ModelAgent(definition, r.provider()))
                .actor(definition.role())
                .retry(RetryPolicy.exponential(3, r.retryBackoff()))
                .exitGate(r.policy().asGate("policy"))
                .build();
    }

    /** Writes every file-like artifact in the store into the workspace and records exactly what was written. */
    private static NodeAction assemble(Resources r, AtomicReference<String> baseline) {
        return context -> {
            baseline.set(r.workspace().snapshot());
            List<ArtifactRef> written = new ArrayList<>();
            StringBuilder manifest = new StringBuilder("# Assembly manifest\n\n");
            for (String name : context.artifacts().names()) {
                if (!name.contains("/") || ALLOWED_PATH_PREFIXES.stream().noneMatch(name::startsWith)) {
                    continue;
                }
                ArtifactVersion version = context.artifacts().latest(name).orElseThrow();
                r.workspace().write(name, version.content());
                written.add(version.ref());
                manifest.append("- ").append(version.ref()).append("  sha256:")
                        .append(version.contentHash(), 0, 12).append('\n');
            }
            if (written.isEmpty()) {
                throw new IllegalStateException("Nothing to assemble: no file artifacts in the store");
            }
            return List.of(new ProducedArtifact(MANIFEST, manifest.toString(), written, "assembled " + written.size() + " files"));
        };
    }

    private static NodeAction buildAndTest(Resources r) {
        return context -> {
            ArtifactVersion manifest = context.artifacts().latest(MANIFEST)
                    .orElseThrow(() -> new IllegalStateException("No assembly manifest to build from"));
            BuildResult result = r.buildRunner().run(r.workspace().root());
            if (!result.success()) {
                throw new IllegalStateException("build failed (exit " + result.exitCode() + "): "
                        + result.output().lines().skip(Math.max(0, result.output().lines().count() - 15))
                        .reduce((a, b) -> a + "\n" + b).orElse(""));
            }
            String report = "# Build report\n\nresult: SUCCESS\nexit code: " + result.exitCode()
                    + "\nduration: " + result.duration() + "\n\n" + result.output();
            return List.of(new ProducedArtifact(BUILD_REPORT, report, List.of(manifest.ref()), "build and tests passed"));
        };
    }

    private static void restore(Resources r, AtomicReference<String> baseline) {
        String id = baseline.get();
        if (id != null) {
            r.workspace().restore(id);
        }
    }
}
