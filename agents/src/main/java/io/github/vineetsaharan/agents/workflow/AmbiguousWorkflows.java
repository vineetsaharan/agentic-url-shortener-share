package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.agent.Prompts;
import io.github.vineetsaharan.agents.analysis.VaguenessAnalyzer;
import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ModelResponse;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.engine.NodeAction;
import io.github.vineetsaharan.orchestrator.engine.NodeBinding;
import io.github.vineetsaharan.orchestrator.engine.PlanContext;
import io.github.vineetsaharan.orchestrator.engine.PlanExtension;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.Question;
import io.github.vineetsaharan.orchestrator.engine.RetryPolicy;
import io.github.vineetsaharan.orchestrator.engine.Workflow;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.github.vineetsaharan.agents.workflow.BrownfieldWorkflows.CHANGE_REQUEST;

/**
 * A request that may be too vague to plan, such as "make login more secure". The plan is not known in advance:
 *
 * <pre>
 * analyze-request ─▶ clarify (only if vague; asks a person) ─▶ decide-plan [approval] ─▶ ...grows into the change plan
 * </pre>
 *
 * <p>The first step scores the request. If it is specific enough, {@code clarify} is skipped. Otherwise a person answers a few
 * questions. {@code decide-plan} then turns the request and any answers into a decision, and the nodes that carry it out are
 * <em>added to the running plan</em> after the person approves exactly which nodes those are. A combination the recorded
 * scenarios cannot handle ends in a single node that hands the problem back to a person, instead of guessing.
 */
public final class AmbiguousWorkflows {

    public static final String AMBIGUITY_REPORT = "ambiguity-report";
    public static final String CLARIFICATIONS = "clarifications";
    public static final String RESOLVED = "resolved-requirement";
    public static final String PLAN_PROPOSAL = "plan-proposal";

    public static final String RISK_BASED = "RISK_BASED_STEP_UP";
    public static final String MANUAL = "MANUAL_PLANNING";

    private static final String ANSWER_PREFIX = "answer.";
    static final String RISKY_ONLY = "only when the sign-in looks risky";

    private AmbiguousWorkflows() {
    }

    public static Workflow create(SdlcWorkflows.Resources r) {
        NodeId analyze = NodeId.of("analyze-request");
        NodeId clarify = NodeId.of("clarify");
        NodeId decide = NodeId.of("decide-plan");

        WorkflowGraph graph = WorkflowGraph.builder()
                .node(new NodeSpec(analyze, "Score how specific the request is", Set.of(), false))
                .node(new NodeSpec(clarify, "Ask a person the questions that decide the plan", Set.of(analyze), false))
                .node(new NodeSpec(decide, "Decide the plan and extend the workflow with it", Set.of(clarify), true))
                .build();

        NodeBinding analyzeBinding = NodeBinding.builder("analyze-request", analyzeAction()).actor("ambiguity-analyzer").build();

        NodeBinding clarifyBinding = NodeBinding.builder("clarify", clarifyAction(r)).actor("clarifier")
                .skipWhen(context -> context.artifacts().latest(AMBIGUITY_REPORT)
                                .map(report -> VaguenessAnalyzer.parseScore(report.content()) < VaguenessAnalyzer.CLARIFY_THRESHOLD)
                                .orElse(false),
                        "the request is specific enough to plan without asking a person")
                .build();

        NodeBinding decideBinding = NodeBinding.builder("decide-plan", decideAction()).actor("planner")
                .retry(RetryPolicy.exponential(2, r.retryBackoff()))
                .exitGate(r.policy().asGate("policy"))
                .planner(context -> plan(r, context)).build();

        return new Workflow(graph, List.of(analyzeBinding, clarifyBinding, decideBinding));
    }

    public static void seedInputs(io.github.vineetsaharan.orchestrator.artifact.ArtifactStore store, String request,
                                  String apiContract, String baselineManifest) {
        BrownfieldWorkflows.seedInputs(store, request, apiContract, baselineManifest);
    }

    // ------------------------------------------------------------------ the three steps

    private static NodeAction analyzeAction() {
        return context -> {
            ArtifactVersion request = context.artifacts().latest(CHANGE_REQUEST).orElseThrow();
            VaguenessAnalyzer.Report report = VaguenessAnalyzer.analyze(request.content());
            return List.of(new ProducedArtifact(AMBIGUITY_REPORT, report.toMarkdown(), List.of(request.ref()),
                    "score " + report.score()));
        };
    }

    private static NodeAction clarifyAction(SdlcWorkflows.Resources r) {
        return context -> {
            ArtifactVersion request = context.artifacts().latest(CHANGE_REQUEST).orElseThrow();
            ArtifactVersion report = context.artifacts().latest(AMBIGUITY_REPORT).orElseThrow();
            ModelResponse response = r.provider().complete(new ModelRequest("clarifier", Prompts.load("clarifier"),
                    "Ask the questions that decide the plan.", Map.of(CHANGE_REQUEST, request.content(), AMBIGUITY_REPORT, report.content()),
                    context.feedback(), context.attempt(), context.isFallback()));
            String questionText = ArtifactBlocks.parse(response.content()).stream()
                    .filter(block -> block.name().equals("questions")).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("The clarifier returned no 'questions' block")).content();
            List<Question> questions = QuestionFormat.parse(questionText);

            Map<String, String> answers = context.humanInput().ask(questions);

            StringBuilder record = new StringBuilder("# Clarifications\n\nOriginal request: ").append(request.content().strip()).append("\n\n");
            for (Question question : questions) {
                record.append("Q: ").append(question.text()).append("\nA: ").append(answers.get(question.id())).append("\n\n");
            }
            record.append("Machine-readable:\n");
            answers.forEach((id, value) -> record.append(ANSWER_PREFIX).append(id).append(": ").append(value).append('\n'));
            return List.of(new ProducedArtifact(CLARIFICATIONS, record.toString(), List.of(request.ref(), report.ref()),
                    questions.size() + " questions answered by a person"));
        };
    }

    /** Turns the request and any answers into a decision, the clarified requirement, and (for the supported path) the change spec. */
    private static NodeAction decideAction() {
        return context -> {
            ArtifactVersion request = context.artifacts().latest(CHANGE_REQUEST).orElseThrow();
            var clarifications = context.artifacts().latest(CLARIFICATIONS);
            Map<String, String> answers = clarifications.map(c -> answersOf(c.content())).orElse(Map.of());
            Decision decision = decide(request.content(), answers);

            List<io.github.vineetsaharan.orchestrator.artifact.ArtifactRef> inputs = new java.util.ArrayList<>(List.of(request.ref()));
            clarifications.ifPresent(c -> inputs.add(c.ref()));

            StringBuilder resolved = new StringBuilder("# Resolved requirement\n\n");
            resolved.append("Original request: ").append(request.content().strip()).append("\n");
            if (decision.path().equals(RISK_BASED)) {
                resolved.append("Change: ").append(decision.statement()).append("\n");
            } else {
                resolved.append("Change: (none planned automatically)\n");
            }
            resolved.append("Clarified by: ").append(answers.isEmpty() ? "no questions were needed" : "a person answered " + answers.size() + " questions").append("\n");
            answers.forEach((id, value) -> resolved.append("Decision ").append(id).append(": ").append(value).append('\n'));

            StringBuilder proposal = new StringBuilder("# Plan proposal\n\npath: ").append(decision.path()).append("\n\n").append(decision.rationale()).append('\n');

            List<ProducedArtifact> outputs = new java.util.ArrayList<>();
            outputs.add(new ProducedArtifact(RESOLVED, resolved.toString(), inputs, "request resolved to a decision"));
            outputs.add(new ProducedArtifact(PLAN_PROPOSAL, proposal.toString(), inputs, decision.path()));
            if (decision.path().equals(RISK_BASED)) {
                StringBuilder spec = new StringBuilder("## 0. Decisions that shaped this change\n\n");
                spec.append("Original request: ").append(request.content().strip()).append("\n\n");
                if (answers.isEmpty()) {
                    spec.append("The request was specific enough that no questions were asked.\n\n");
                } else {
                    answers.forEach((id, value) -> spec.append("- ").append(id).append(": ").append(value).append('\n'));
                    spec.append('\n');
                }
                spec.append(BrownfieldReplay.recordedChangeSpec());
                outputs.add(new ProducedArtifact(BrownfieldWorkflows.CHANGE_SPEC, spec.toString(), inputs, "change specification after clarification"));
            }
            return outputs;
        };
    }

    // ------------------------------------------------------------------ the decision and the plan it leads to

    record Decision(String path, String statement, String rationale) { }

    static Decision decide(String request, Map<String, String> answers) {
        String text = request.toLowerCase(Locale.ROOT);
        if (answers.isEmpty()) {
            if (text.contains("risk-based") && text.contains("step-up")) {
                return new Decision(RISK_BASED, request.strip(),
                        "The request already names the mechanism, so it was planned as written: a change to the existing sign-in.");
            }
            return new Decision(MANUAL, "",
                    "The request is not specific enough to plan and no questions were answered. A person must say what is wanted.");
        }
        boolean riskyOnly = RISKY_ONLY.equals(answers.get("friction"));
        boolean takeoverOrStuffing = answers.getOrDefault("threat", "").startsWith("account takeover")
                || answers.getOrDefault("threat", "").startsWith("credential stuffing");
        boolean passwordsStay = "not now".equals(answers.get("passwordless"));
        if (riskyOnly && takeoverOrStuffing && passwordsStay) {
            return new Decision(RISK_BASED,
                    "Add risk-based step-up authentication to the existing login, asking for a one-time code only when the sign-in looks risky "
                            + "(an unfamiliar device, a new country, repeated failures).",
                    "The answers point at the supported change: a second step only when risk is high protects against takeover and credential "
                            + "stuffing with little friction, and passwords stay. Delivery channel '" + answers.getOrDefault("delivery", "unspecified")
                            + "' is handled by the pluggable sender, so it does not change the code.");
        }
        return new Decision(MANUAL, "",
                "These answers (" + answers + ") describe work this system has no recorded plan for, such as a second step on every sign-in, "
                        + "dropping passwords, or a different threat. Automating it would mean guessing, so it is handed back to a person.");
    }

    private static Map<String, String> answersOf(String clarifications) {
        Map<String, String> answers = new LinkedHashMap<>();
        for (String line : clarifications.split("\\R")) {
            if (line.startsWith(ANSWER_PREFIX)) {
                int colon = line.indexOf(':');
                answers.put(line.substring(ANSWER_PREFIX.length(), colon), line.substring(colon + 1).strip());
            }
        }
        return answers;
    }

    private static PlanExtension plan(SdlcWorkflows.Resources r, PlanContext context) {
        String proposal = context.outputs().stream().filter(o -> o.name().equals(PLAN_PROPOSAL)).findFirst()
                .map(ProducedArtifact::content).orElse("");
        NodeId decide = NodeId.of("decide-plan");
        if (proposal.contains("path: " + RISK_BASED)) {
            List<BrownfieldWorkflows.Planned> tail = BrownfieldWorkflows.tail(r, RESOLVED, Set.of(decide));
            return new PlanExtension("the decision is a change to the existing sign-in: add the brownfield change plan",
                    tail.stream().map(BrownfieldWorkflows.Planned::spec).toList(),
                    tail.stream().map(BrownfieldWorkflows.Planned::binding).toList());
        }
        NodeBinding manual = NodeBinding.builder("manual-planning", ctx -> {
            ArtifactVersion resolved = ctx.artifacts().latest(RESOLVED).orElseThrow();
            return List.of(new ProducedArtifact("docs/manual-planning-needed.md",
                    "# Manual planning needed\n\nThis request was not turned into automated work.\n\n" + resolved.content()
                            + "\nA person should decide what to build and start a new run with a specific request.\n",
                    List.of(resolved.ref()), "automation declined"));
        }).actor("planner").build();
        return new PlanExtension("no automated plan exists for this decision; hand it back to a person",
                List.of(new NodeSpec(NodeId.of("manual-planning"), "Hand the problem back to a person", Set.of(decide), true)),
                List.of(manual));
    }
}
