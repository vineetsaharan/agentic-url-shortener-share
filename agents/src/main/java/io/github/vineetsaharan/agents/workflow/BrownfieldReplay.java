package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.agent.AgentDefinition;
import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.artifact.ArtifactBlocks.Block;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ModelResponse;
import io.github.vineetsaharan.agents.model.ScriptedModelProvider;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replays the brownfield change: the move from the frozen v1 baseline to the live v2 tree.
 *
 * <p>The change agents do not carry a copy of the new code. Their answers are the difference between the two source trees,
 * so a replay cannot drift from the product. Only files that differ are returned, which is what makes the change minimal:
 * everything unchanged in v1 is simply never mentioned. Every differing file must fall under exactly one agent's write
 * grant; a file nobody may write is an error. The documentation and release agents compose their answers from the change
 * manifest and the two build reports they are given.
 */
public final class BrownfieldReplay {

    private static final String RECORDINGS = "/recordings/brownfield/";
    private static final Pattern MANIFEST_ROW = Pattern.compile("^\\| (\\S+) \\| (ADDED|MODIFIED|UNCHANGED \\(resubmitted\\)) \\|", Pattern.MULTILINE);

    private BrownfieldReplay() {
    }

    public static String changeRequest() {
        return resource("change-request.md").strip();
    }

    /** The recorded change specification, reused by the ambiguous scenario once a person has settled the open questions. */
    static String recordedChangeSpec() {
        return ArtifactBlocks.parse(resource("change-analyst.md")).get(0).content();
    }

    /** @param baselineRoot the v1 tree; @param changedRoot the tree the change should produce (the live repository) */
    public static ScriptedModelProvider provider(Path baselineRoot, Path changedRoot) {
        Map<String, List<Block>> byRole = changesByRole(baselineRoot, changedRoot);
        List<Block> tests = new ArrayList<>(ArtifactBlocks.parse(resource("change-test-plan.md")));
        tests.addAll(byRole.get("test-engineer-change"));

        return new ScriptedModelProvider()
                .onText("change-analyst", resource("change-analyst.md"))
                .onText("architect-change", resource("change-design.md"))
                .onText("contract-editor", ArtifactBlocks.format(byRole.get("contract-editor")))
                .onText("implementer-schema", ArtifactBlocks.format(byRole.get("implementer-schema")))
                .onText("implementer-risk", ArtifactBlocks.format(byRole.get("implementer-risk")))
                .onText("test-engineer-change", ArtifactBlocks.format(tests))
                .on("doc-writer-change", BrownfieldReplay::changeSummary)
                .on("release-manager-change", BrownfieldReplay::releaseReadiness);
    }

    /** Every added or modified file, grouped by the agent whose write grant covers it. */
    static Map<String, List<Block>> changesByRole(Path baselineRoot, Path changedRoot) {
        Map<String, List<String>> grants = new LinkedHashMap<>();
        grants.put("contract-editor", BrownfieldWorkflows.CONTRACT_WRITES);
        grants.put("implementer-schema", BrownfieldWorkflows.SCHEMA_WRITES);
        grants.put("implementer-risk", BrownfieldWorkflows.RISK_WRITES);
        grants.put("test-engineer-change", BrownfieldWorkflows.TEST_WRITES);

        Map<String, List<Block>> result = new LinkedHashMap<>();
        grants.keySet().forEach(role -> result.put(role, new ArrayList<>()));
        for (ChangeSet.Change change : ChangeSet.between(baselineRoot, changedRoot).changes()) {
            String owner = grants.entrySet().stream()
                    .filter(entry -> AgentDefinition.allows(entry.getValue(), change.name()))
                    .map(Map.Entry::getKey).findFirst()
                    .orElseThrow(() -> new IllegalStateException("No change agent is allowed to write '" + change.name()
                            + "'. Extend a write grant in BrownfieldWorkflows or revert the file."));
            for (String line : change.content().split("\n", -1)) {
                if (line.strip().equals("===END===") || line.startsWith("===ARTIFACT:")) {
                    throw new IllegalStateException(change.name() + " contains a line that would corrupt the artifact format");
                }
            }
            result.get(owner).add(new Block(change.name(), change.content()));
        }
        return result;
    }

    // ------------------------------------------------------------------ composed documents

    private record ManifestRow(String file, String status) { }

    private static List<ManifestRow> rows(String manifest) {
        List<ManifestRow> rows = new ArrayList<>();
        Matcher m = MANIFEST_ROW.matcher(manifest);
        while (m.find()) {
            rows.add(new ManifestRow(m.group(1), m.group(2)));
        }
        return rows;
    }

    private static String line(String text, String prefix) {
        for (String line : text.split("\\R")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).strip();
            }
        }
        return "";
    }

    private static ModelResponse changeSummary(ModelRequest request) {
        String manifest = request.inputs().getOrDefault(BrownfieldWorkflows.CHANGE_MANIFEST, "");
        String impact = request.inputs().getOrDefault(BrownfieldWorkflows.IMPACT_REPORT, "");
        List<ManifestRow> rows = rows(manifest);

        StringBuilder md = new StringBuilder("# Change summary: risk-based step-up authentication\n\n");
        md.append("## What changed\n\n")
                .append("A correct password is now scored against risk signals. Low risk signs in as before; medium risk needs a one-time code ")
                .append("before a token is issued; very high risk is refused. The reasoning is in the change design.\n\n");
        md.append("## Files\n\n");
        for (String status : List.of("ADDED", "MODIFIED")) {
            List<String> names = rows.stream().filter(r -> r.status().equals(status)).map(ManifestRow::file).toList();
            md.append(status.equals("ADDED") ? "Added" : "Modified").append(" (").append(names.size()).append("):\n");
            names.forEach(name -> md.append("- ").append(name).append('\n'));
            md.append('\n');
        }
        md.append("## Left untouched on purpose\n\n")
                .append(line(manifest, "Untouched baseline files: ")).append(" baseline files are unchanged.\n")
                .append("Packages with no dependency on this change: ").append(line(impact, "Packages with no dependency on the change: ")).append(".\n\n");
        md.append("## New configuration\n\n")
                .append("| Setting | Meaning | Default |\n|---|---|---|\n")
                .append("| `shortener.auth.risk.*-weight` | How much each signal adds to the score | 40 / 30 / 20 / 10 |\n")
                .append("| `shortener.auth.risk.step-up-threshold` | Score that asks for a one-time code | 40 |\n")
                .append("| `shortener.auth.risk.deny-threshold` | Score that refuses the attempt | 90 |\n")
                .append("| `shortener.auth.otp.ttl`, `max-attempts` | Challenge lifetime and attempts | 5 minutes, 3 |\n")
                .append("| `shortener.auth.otp.delivery` | How codes are delivered; `log` is development only | none (must be set) |\n\n");
        md.append("## Operations\n\n")
                .append("- New metric: `shortener_auth_risk_decisions_total{decision}` counts ALLOW, STEP_UP and DENY.\n")
                .append("- A deployment must provide a `ChallengeSender`; without one the service does not start.\n")
                .append("- Clients should send `X-Device-Id`; the edge should set `X-Country-Code`.\n\n");
        md.append("## Rollback\n\n")
                .append("Redeploy the previous version. The new tables and column are ignored by it. To disable the feature without a release, ")
                .append("raise `step-up-threshold` above 100.\n");
        return ModelResponse.of(ArtifactBlocks.format(new Block("docs/change-summary.md", md.toString())));
    }

    private static ModelResponse releaseReadiness(ModelRequest request) {
        String before = request.inputs().getOrDefault(RegressionGate.BASELINE_REPORT, "");
        String after = request.inputs().getOrDefault(SdlcWorkflows.BUILD_REPORT, "");
        String manifest = request.inputs().getOrDefault(BrownfieldWorkflows.CHANGE_MANIFEST, "");

        var tBefore = BuildReports.testTotals(before);
        var tAfter = BuildReports.testTotals(after);
        boolean evidenced = BuildReports.buildSucceeded(before) && BuildReports.buildSucceeded(after)
                && tBefore.isPresent() && tAfter.isPresent() && tBefore.get().clean() && tAfter.get().clean()
                && tAfter.get().run() >= tBefore.get().run();
        String verdict = evidenced
                ? "Ready with conditions: nothing that passed before fails now, and the conditions below must be accepted by a human."
                : "NOT READY: the reports do not show the same tests passing before and after the change.";

        String content = "# Release readiness: risk-based step-up authentication\n\n## Summary\n" + verdict + "\n\n"
                + "## Regression evidence\n"
                + "- Before the change: " + tBefore.map(BuildReports.TestTotals::line).orElse("no test summary found") + "\n"
                + "- After the change: " + tAfter.map(BuildReports.TestTotals::line).orElse("no test summary found") + "\n"
                + (tBefore.isPresent() && tAfter.isPresent()
                ? "- Tests added: " + (tAfter.get().run() - tBefore.get().run()) + " (the total did not go down).\n" : "")
                + "\n## What changed\n"
                + "- Added: " + line(manifest, "Added: ") + " files. Modified: " + line(manifest, "Modified: ") + " files.\n"
                + "- Untouched baseline files: " + line(manifest, "Untouched baseline files: ") + ".\n\n"
                + "## Risks and trade-offs\n"
                + "- The default risk weights and thresholds are untuned; watch the decision metric and adjust by configuration.\n"
                + "- The device identifier is chosen by the client, so it is a signal, not proof.\n"
                + "- One-time codes can be phished; a stronger second factor is future work.\n\n"
                + "## Conditions before release\n"
                + "- A real `ChallengeSender` (email or SMS) must be provided; the development sender writes codes to the log.\n"
                + "- Rate limiting on the sign-in endpoints at the gateway is still needed.\n"
                + "- The migration is forward-only and was verified on H2 in PostgreSQL mode only.\n\n"
                + "## Rollback plan\n"
                + "Redeploy the previous version; raise the step-up threshold above 100 to switch the feature off without a release.\n";
        return ModelResponse.of(ArtifactBlocks.format(new Block("docs/change-release-readiness.md", content)));
    }

    private static String resource(String name) {
        try (InputStream in = BrownfieldReplay.class.getResourceAsStream(RECORDINGS + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing recording " + RECORDINGS + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read recording " + name, e);
        }
    }
}
