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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Replays the greenfield build: scripted agents that answer with the real baseline.
 *
 * <p>The implementation and test agents do not carry a second copy of the code. They read the shortener source
 * tree from the repository, so the replay can never drift from the code that is actually built and tested. Every file
 * must be owned by exactly one agent's write grant; a file nobody may write is an error, not a silent omission. The
 * narrative documents (requirements, design, test plan) are recorded resources, and the documentation and release
 * agents compose their answers from the inputs they are given, so they report what the build actually produced.
 */
public final class GreenfieldReplay {

    private static final String RECORDINGS = "/recordings/greenfield/";
    private static final Set<String> TEXT_EXTENSIONS = Set.of("java", "xml", "yml", "yaml", "sql", "properties", "md", "json");
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of("target", "data", "logs");
    private static final Pattern TEST_TOTALS = Pattern.compile("Tests run: (\\d+), Failures: (\\d+), Errors: (\\d+), Skipped: (\\d+)\\s*$",
            Pattern.MULTILINE);

    private GreenfieldReplay() {
    }

    /** The original requirement brief, the human input of the greenfield run. */
    public static String requirementBrief() {
        return resource("requirement-brief.md");
    }

    public static ScriptedModelProvider provider(Path repositoryRoot) {
        Map<String, List<Block>> byRole = sourceFilesByRole(repositoryRoot);
        List<Block> testPlan = ArtifactBlocks.parse(resource("test-plan.md"));
        List<Block> testBlocks = new ArrayList<>(testPlan);
        testBlocks.addAll(byRole.get("test-engineer"));

        return new ScriptedModelProvider()
                .onText("requirements-analyst", resource("requirements-analyst.md"))
                .onText("architect", resource("architect.md"))
                .onText("implementer-core", ArtifactBlocks.format(byRole.get("implementer-core")))
                .onText("implementer-analytics", ArtifactBlocks.format(byRole.get("implementer-analytics")))
                .onText("implementer-auth", ArtifactBlocks.format(byRole.get("implementer-auth")))
                .onText("test-engineer", ArtifactBlocks.format(testBlocks))
                .on("doc-writer", GreenfieldReplay::documentation)
                .on("release-manager", GreenfieldReplay::releaseReadiness);
    }

    // ------------------------------------------------------------------ source tree

    /** Every shortener source file, grouped by the agent whose write grant covers it. */
    static Map<String, List<Block>> sourceFilesByRole(Path repositoryRoot) {
        Map<String, List<String>> grants = new LinkedHashMap<>();
        grants.put("implementer-core", SdlcWorkflows.CORE_WRITES);
        grants.put("implementer-analytics", SdlcWorkflows.ANALYTICS_WRITES);
        grants.put("implementer-auth", SdlcWorkflows.AUTH_WRITES);
        grants.put("test-engineer", SdlcWorkflows.TEST_WRITES);

        Map<String, List<Block>> result = new LinkedHashMap<>();
        grants.keySet().forEach(role -> result.put(role, new ArrayList<>()));

        Path module = repositoryRoot.resolve("shortener-service");
        for (Path file : listFiles(module)) {
            String name = "shortener-service/" + module.relativize(file).toString().replace('\\', '/');
            String owner = grants.entrySet().stream()
                    .filter(entry -> AgentDefinition.allows(entry.getValue(), name))
                    .map(Map.Entry::getKey).findFirst()
                    .orElseThrow(() -> new IllegalStateException("No agent is allowed to write '" + name
                            + "'. Extend a write grant in SdlcWorkflows or exclude the file."));
            result.get(owner).add(new Block(name, read(file, name)));
        }
        result.values().forEach(blocks -> blocks.sort(Comparator.comparing(Block::name)));
        return result;
    }

    private static List<Path> listFiles(Path module) {
        try (Stream<Path> walk = Files.walk(module)) {
            return walk.filter(Files::isRegularFile)
                    .filter(path -> module.relativize(path).getNameCount() >= 1)
                    .filter(path -> !isInSkippedDirectory(module, path))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read source tree " + module, e);
        }
    }

    private static boolean isInSkippedDirectory(Path module, Path file) {
        Path relative = module.relativize(file);
        return relative.getNameCount() > 1 && SKIPPED_DIRECTORIES.contains(relative.getName(0).toString());
    }

    private static String read(Path file, String name) {
        String extension = name.substring(name.lastIndexOf('.') + 1);
        if (!TEXT_EXTENSIONS.contains(extension)) {
            throw new IllegalStateException("Unexpected file type in the source tree: " + name);
        }
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            for (String line : content.split("\n", -1)) {
                if (line.strip().equals("===END===") || line.startsWith("===ARTIFACT:")) {
                    throw new IllegalStateException(name + " contains a line that would corrupt the artifact format");
                }
            }
            return content;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    // ------------------------------------------------------------------ composed documents

    /** Architecture overview built from the actual manifest, and a runbook for the service as implemented. */
    private static ModelResponse documentation(ModelRequest request) {
        String manifest = request.inputs().getOrDefault(SdlcWorkflows.MANIFEST, "");
        Map<String, List<String>> byPackage = new LinkedHashMap<>();
        int tests = 0;
        for (String line : manifest.split("\n")) {
            Matcher m = Pattern.compile("^- (\\S+)@\\d+ ").matcher(line);
            if (!m.find()) {
                continue;
            }
            String name = m.group(1);
            if (name.startsWith(SdlcWorkflows.TEST_BASE)) {
                tests++;
            } else if (name.startsWith(SdlcWorkflows.SOURCE_BASE)) {
                String rest = name.substring(SdlcWorkflows.SOURCE_BASE.length());
                String pkg = rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : "(application)";
                byPackage.computeIfAbsent(pkg, key -> new ArrayList<>()).add(rest.substring(rest.lastIndexOf('/') + 1));
            }
        }

        StringBuilder architecture = new StringBuilder("# Architecture\n\n")
                .append("This describes what was assembled in this run; the reasoning behind it is in the design document.\n\n")
                .append("## Components\n\n");
        byPackage.forEach((pkg, files) -> architecture.append("- **").append(pkg).append("**: ")
                .append(String.join(", ", files)).append('\n'));
        architecture.append("\nTest sources assembled: ").append(tests).append(" files.\n\n")
                .append("## Data flow\n\n")
                .append("1. A client creates a link; it is validated, given a unique code, and stored with a counter row.\n")
                .append("2. A redirect resolves the code through a per-instance cache, answers 302, and queues a click.\n")
                .append("3. A background worker writes the click and increments the counter; a full queue drops the click.\n")
                .append("4. Analytics read the counter and group events by country and day for the link's owner.\n\n")
                .append("## Key decisions\n\n")
                .append("See the design document: 302 over 301, block-reserved scrambled codes, availability over ")
                .append("consistency for analytics, country from an edge header, per-instance cache.\n");

        return ModelResponse.of(ArtifactBlocks.format(
                new Block("docs/architecture.md", architecture.toString()),
                new Block("docs/runbook.md", runbook())));
    }

    private static String runbook() {
        return """
                # Runbook

                ## Run
                Requires JDK 21. `java -jar shortener-service-<version>.jar`. The public API listens on 8080 and the
                operations endpoints on 8081; route only 8080 to clients.

                ## Configuration (environment variables)
                | Variable | Meaning | Default |
                |----------|---------|---------|
                | `SHORTENER_BASE_URL` | Prefix used in returned short URLs | `http://localhost:8080` |
                | `SHORTENER_JWT_SECRET` | Token signing key, at least 32 bytes. Required in any shared environment | random per process |
                | `SHORTENER_DB_URL`, `SHORTENER_DB_USER`, `SHORTENER_DB_PASSWORD` | Database connection | local H2 file |
                | `SHORTENER_MANAGEMENT_PORT` | Port for health and metrics | `8081` |

                Run with `-Duser.timezone=UTC`; analytics buckets clicks by UTC day.

                ## Health and metrics
                - Health: `GET :8081/actuator/health`. Metrics: `GET :8081/actuator/prometheus`.
                - Watch: `shortener_clicks_dropped_total` (should stay flat), `shortener_clicks_failed_total`,
                  `shortener_clicks_queue_size` (near its capacity means the database is slow),
                  `shortener_urls_shortened_total`, and `http_server_requests_seconds` for the redirect
                  (buckets at 25, 50, 100 and 250 ms; the target is p99 under 100 ms).

                ## Logs
                JSON on standard output. Every line carries `correlationId`. Error responses include `correlation_id`;
                ask for it when a user reports a problem and search the logs for it.

                ## Troubleshooting
                | Symptom | Likely cause | Action |
                |---------|--------------|--------|
                | Redirects slow | Cache misses and a slow database | Check database latency and the cache size setting |
                | Dropped clicks rising | Queue full because click writes are slow | Check database health; analytics is lagging, redirects are unaffected |
                | Startup fails with "Sequence step is ... block-size" | Migration and configuration disagree | Make `shortener.code.block-size` equal the step of `short_code_seq` |
                | Startup fails on the JWT secret | Secret shorter than 32 bytes | Set a longer `SHORTENER_JWT_SECRET` |
                | Every user suddenly signed out | Instance restarted without a configured secret | Configure `SHORTENER_JWT_SECRET` |
                | A user gets 429 on sign-in | Temporary lockout after repeated failures | Wait for `Retry-After` seconds |
                | A deleted link still redirects on some instances | Per-instance cache | Expires within ten minutes |

                ## Rollback
                Redeploy the previous jar. Schema changes are forward-only migrations, so a release that adds one needs a
                compatible previous version or a restore.
                """;
    }

    /** Release assessment composed from the build report it is given; it never claims a pass it cannot see. */
    private static ModelResponse releaseReadiness(ModelRequest request) {
        String report = request.inputs().getOrDefault(SdlcWorkflows.BUILD_REPORT, "");
        boolean buildPassed = report.contains("result: SUCCESS") && report.contains("BUILD SUCCESS");
        Matcher totals = TEST_TOTALS.matcher(report);
        String lastTotals = null;
        int run = 0;
        int problems = 0;
        while (totals.find()) {
            lastTotals = totals.group().strip();
            run = Integer.parseInt(totals.group(1));
            problems = Integer.parseInt(totals.group(2)) + Integer.parseInt(totals.group(3));
        }
        boolean testsEvidenced = lastTotals != null && run > 0 && problems == 0;

        String verdict = buildPassed && testsEvidenced
                ? "Ready with conditions: the build and tests passed; the conditions below must be accepted by a human."
                : "NOT READY: the build report does not show a successful build with passing tests.";

        String content = "# Release readiness\n\n## Summary\n" + verdict + "\n\n"
                + "## Evidence\n"
                + "- Build: " + (buildPassed ? "SUCCESS" : "no successful build recorded") + "\n"
                + "- Tests: " + (lastTotals != null ? lastTotals : "no test summary found in the build report") + "\n"
                + "- Guardrails, approvals and every attempt are in the audit log, which is hash-chained and verifiable.\n\n"
                + "## Risks and trade-offs\n"
                + "- Click analytics use an in-memory queue; events queued during a crash are lost (counted when dropped).\n"
                + "- Caches are per instance; a deleted link can keep redirecting elsewhere for up to ten minutes.\n"
                + "- Redirect latency (p99 under 100 ms) is a design target that has not been load tested.\n\n"
                + "## Assumptions and limitations\n"
                + "- Verified on H2 in PostgreSQL mode only; PostgreSQL itself has not been exercised.\n"
                + "- No rate limiting yet (planned for the gateway); no refresh tokens, multi-factor or risk-based sign-in.\n"
                + "- Country comes from an edge header; without one, clicks are recorded as unknown.\n\n"
                + "## Rollback plan\n"
                + "Redeploy the previous artifact. The initial schema has no earlier version to return to; restore from backup.\n";
        return ModelResponse.of(ArtifactBlocks.format(new Block("docs/release-readiness.md", content)));
    }

    // ------------------------------------------------------------------ resources

    private static String resource(String name) {
        try (InputStream in = GreenfieldReplay.class.getResourceAsStream(RECORDINGS + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing recording " + RECORDINGS + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read recording " + name, e);
        }
    }
}
