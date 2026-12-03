package io.github.vineetsaharan.agents.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * What a change request is expected to touch, and what it should leave alone. It is both a document for the human
 * reviewing the plan and, through its machine-readable scope lines, the boundary the later steps are held to.
 */
public record ImpactReport(
        String changeRequest,
        List<String> terms,
        List<String> seeds,
        List<String> areaPackages,
        List<String> areaClasses,
        List<String> endpoints,
        List<String> tables,
        List<String> configurationClasses,
        Map<String, List<String>> outsideDependents,
        List<String> impactedTests,
        List<String> contractPaths,
        List<String> untouchedPackages,
        List<String> highImpactReasons,
        List<String> scope) {

    /**
     * Everything is copied, keeping the order given. The report is also the boundary later steps are held to, so nothing that
     * built it, or reads it, may change it afterwards.
     */
    public ImpactReport {
        terms = List.copyOf(terms);
        seeds = List.copyOf(seeds);
        areaPackages = List.copyOf(areaPackages);
        areaClasses = List.copyOf(areaClasses);
        endpoints = List.copyOf(endpoints);
        tables = List.copyOf(tables);
        configurationClasses = List.copyOf(configurationClasses);
        Map<String, List<String>> dependents = new LinkedHashMap<>();
        outsideDependents.forEach((dependent, uses) -> dependents.put(dependent, List.copyOf(uses)));
        outsideDependents = Collections.unmodifiableMap(dependents);
        impactedTests = List.copyOf(impactedTests);
        contractPaths = List.copyOf(contractPaths);
        untouchedPackages = List.copyOf(untouchedPackages);
        highImpactReasons = List.copyOf(highImpactReasons);
        scope = List.copyOf(scope);
    }

    public static final String SCOPE_PREFIX = "scope: ";

    public String toMarkdown() {
        StringBuilder md = new StringBuilder("# Impact analysis\n\n");
        md.append("**Change request:** ").append(changeRequest).append("\n\n");
        md.append("Words used to find the affected code: ").append(terms.isEmpty() ? "(none)" : String.join(", ", terms)).append("\n\n");

        md.append("## Where the change lands\n\n");
        md.append("Code directly named by the request: ").append(listOrNone(seeds)).append("\n\n");
        md.append("Because the system is organised by feature, the change area is the whole feature package(s): ")
                .append(listOrNone(areaPackages)).append("\n\n");
        md.append("Classes in the change area (").append(areaClasses.size()).append("): ").append(listOrNone(areaClasses)).append("\n\n");

        md.append("## Public surface affected\n\n");
        md.append("HTTP endpoints served by the change area:\n").append(bullets(endpoints));
        md.append("\nPaths in the API contract that these endpoints appear under: ").append(listOrNone(contractPaths)).append("\n\n");

        md.append("## Data affected\n\n");
        md.append("Tables owned by the change area: ").append(listOrNone(tables)).append("\n\n");
        md.append("Configuration classes the area depends on (likely to gain settings): ").append(listOrNone(configurationClasses)).append("\n\n");

        md.append("## Regression exposure\n\n");
        md.append("Code outside the change area that depends on it. It should not need to change, but it must keep working:\n");
        if (outsideDependents.isEmpty()) {
            md.append("- (none)\n");
        } else {
            outsideDependents.forEach((dependent, uses) -> md.append("- ").append(dependent).append(" uses ").append(String.join(", ", uses)).append('\n'));
        }
        md.append("\nTests to run (").append(impactedTests.size()).append("): ").append(listOrNone(impactedTests)).append("\n\n");
        md.append("Packages with no dependency on the change: ").append(listOrNone(untouchedPackages)).append("\n\n");

        md.append("## Why this needs a human\n\n").append(bullets(highImpactReasons)).append('\n');

        md.append("## Machine-readable scope\n\n");
        md.append("Later steps may change only these paths; anything else is treated as scope creep and blocked.\n\n```\n");
        scope.forEach(entry -> md.append(SCOPE_PREFIX).append(entry).append('\n'));
        md.append("```\n");
        return md.toString();
    }

    /** Reads the scope lines back out of a rendered report. */
    public static List<String> parseScope(String markdown) {
        List<String> entries = new ArrayList<>();
        for (String line : markdown.split("\\R")) {
            if (line.startsWith(SCOPE_PREFIX)) {
                entries.add(line.substring(SCOPE_PREFIX.length()).strip());
            }
        }
        return entries;
    }

    private static String listOrNone(List<String> values) {
        return values.isEmpty() ? "(none)" : values.stream().collect(Collectors.joining(", "));
    }

    private static String bullets(List<String> values) {
        if (values.isEmpty()) {
            return "- (none)\n";
        }
        return values.stream().map(v -> "- " + v + "\n").collect(Collectors.joining());
    }
}
