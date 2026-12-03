package io.github.vineetsaharan.agents.analysis;

import io.github.vineetsaharan.agents.analysis.CodebaseModel.ClassInfo;
import io.github.vineetsaharan.agents.analysis.CodebaseModel.EndpointInfo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a change request and a {@link CodebaseModel} into an {@link ImpactReport}.
 *
 * <p>The reasoning is the same a careful engineer would apply by hand:
 * <ol>
 *   <li>find the code the request names (by class name, endpoint path or method name);</li>
 *   <li>because packages are organised by feature, treat the owning feature package(s) as the change area;</li>
 *   <li>list what the area exposes (endpoints, the contract paths they appear under, tables) and which configuration
 *       it depends on;</li>
 *   <li>list what outside the area depends on it, and which tests exercise it, including tests that reach it only by
 *       calling its endpoints through a helper;</li>
 *   <li>write down the paths the change may touch. Everything else is out of scope.</li>
 * </ol>
 */
public final class ImpactAnalyzer {

    private static final Pattern CONTRACT_PATH = Pattern.compile("(?m)^ {2}(/\\S*):\\s*$");

    private final String testRoot;

    /** @param basePackage the root Java package of the codebase, for example {@code io.github.vineetsaharan.shortener} */
    public ImpactAnalyzer(String basePackage) {
        String path = basePackage.replace('.', '/');
        this.testRoot = "shortener-service/src/test/java/" + path + "/";
    }

    public ImpactReport analyze(CodebaseModel model, String changeRequest, String contractYaml) {
        ChangeIntent intent = ChangeIntent.of(changeRequest);

        List<ClassInfo> seeds = model.mainClasses().stream().filter(c -> names(c, intent)).toList();
        Set<String> areaPackages = new TreeSet<>();
        seeds.forEach(c -> areaPackages.add(c.packageName()));
        List<ClassInfo> area = model.mainClasses().stream().filter(c -> areaPackages.contains(c.packageName())).toList();
        Set<String> areaFqns = new LinkedHashSet<>();
        area.forEach(c -> areaFqns.add(c.fqn()));

        List<EndpointInfo> endpoints = area.stream().flatMap(c -> c.endpoints().stream()).toList();
        List<String> contractPaths = contractPathsFor(endpoints, contractYaml);
        List<String> tables = area.stream().filter(ClassInfo::isEntity).map(ClassInfo::tableName).distinct().toList();

        List<String> configuration = area.stream().flatMap(c -> c.dependsOn().stream())
                .map(model::find).flatMap(java.util.Optional::stream)
                .filter(c -> !c.test() && c.isConfigurationProperties() && !areaFqns.contains(c.fqn()))
                .map(ClassInfo::fqn).distinct().toList();

        Map<String, List<String>> outside = new LinkedHashMap<>();
        for (ClassInfo candidate : model.mainClasses()) {
            if (areaFqns.contains(candidate.fqn())) {
                continue;
            }
            List<String> uses = candidate.dependsOn().stream().filter(areaFqns::contains).map(ImpactAnalyzer::simple).toList();
            if (!uses.isEmpty()) {
                outside.put(candidate.simpleName(), uses);
            }
        }

        Set<String> testsByReference = new LinkedHashSet<>();
        Set<String> callers = new LinkedHashSet<>();
        for (ClassInfo test : model.testClasses()) {
            if (test.dependsOn().stream().anyMatch(areaFqns::contains)) {
                testsByReference.add(test.fqn());
            }
            if (callsAnyEndpoint(test, endpoints)) {
                callers.add(test.fqn());
            }
        }
        Set<String> impactedTests = new LinkedHashSet<>(testsByReference);
        impactedTests.addAll(callers);
        impactedTests.addAll(model.transitiveDependentsOf(callers).stream()
                .filter(fqn -> model.find(fqn).map(ClassInfo::test).orElse(false)).toList());

        Set<String> untouched = new TreeSet<>(model.mainPackages());
        untouched.removeAll(areaPackages);
        outside.keySet().forEach(name -> model.mainClasses().stream().filter(c -> c.simpleName().equals(name))
                .forEach(c -> untouched.remove(c.packageName())));
        configuration.forEach(fqn -> untouched.remove(packageOf(fqn)));

        List<String> reasons = reasons(area, endpoints, tables, contractPaths);
        List<String> scope = scope(areaPackages, tables, configuration, endpoints, contractPaths, model);

        return new ImpactReport(changeRequest, List.copyOf(intent.terms()),
                seeds.stream().map(ClassInfo::simpleName).toList(),
                areaPackages.stream().toList(),
                area.stream().map(ClassInfo::simpleName).toList(),
                endpoints.stream().map(EndpointInfo::toString).toList(),
                tables, configuration.stream().map(ImpactAnalyzer::simple).toList(), outside,
                impactedTests.stream().map(ImpactAnalyzer::simple).sorted().toList(),
                contractPaths, untouched.stream().toList(), reasons, scope);
    }

    // ------------------------------------------------------------------ matching

    private static boolean names(ClassInfo c, ChangeIntent intent) {
        return intent.relatesTo(c.simpleName())
                || c.endpoints().stream().anyMatch(e -> intent.relatesTo(e.path()))
                || c.methods().stream().anyMatch(intent::relatesTo);
    }

    /** True if the file contains a string literal equal to, or starting with, one of the endpoint paths. */
    private static boolean callsAnyEndpoint(ClassInfo c, List<EndpointInfo> endpoints) {
        for (EndpointInfo endpoint : endpoints) {
            String path = endpoint.path();
            if (path.length() > 1 && c.stringLiterals().stream().anyMatch(s -> s.equals(path) || s.startsWith(path + "/"))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> contractPathsFor(List<EndpointInfo> endpoints, String contractYaml) {
        if (contractYaml == null) {
            return List.of();
        }
        Set<String> inContract = new LinkedHashSet<>();
        Matcher matcher = CONTRACT_PATH.matcher(contractYaml);
        while (matcher.find()) {
            inContract.add(matcher.group(1));
        }
        Set<String> result = new LinkedHashSet<>();
        for (EndpointInfo endpoint : endpoints) {
            for (String contractPath : inContract) {
                if (contractPath.equals(endpoint.path()) || contractPath.startsWith(endpoint.path() + "/")) {
                    result.add(contractPath);
                }
            }
        }
        return List.copyOf(result);
    }

    // ------------------------------------------------------------------ reasons and scope

    private static List<String> reasons(List<ClassInfo> area, List<EndpointInfo> endpoints, List<String> tables, List<String> contractPaths) {
        List<String> reasons = new ArrayList<>();
        boolean authArea = area.stream().anyMatch(c -> c.packageName().endsWith(".auth") || c.packageName().contains(".security"));
        if (authArea) {
            reasons.add("Touches authentication code. A mistake here lets the wrong person in or locks the right one out.");
        }
        if (!tables.isEmpty()) {
            reasons.add("The area owns persisted state (" + String.join(", ", tables) + "); a change may need a schema migration, which cannot be undone in place.");
        }
        if (!contractPaths.isEmpty()) {
            reasons.add("Changes behaviour visible to API clients (" + String.join(", ", contractPaths) + "); the contract must change first and clients must stay compatible.");
        } else if (!endpoints.isEmpty()) {
            reasons.add("Changes behaviour of public endpoints that are not described in the contract.");
        }
        return reasons;
    }

    private List<String> scope(Set<String> areaPackages, List<String> tables, List<String> configuration,
                               List<EndpointInfo> endpoints, List<String> contractPaths, CodebaseModel model) {
        List<String> scope = new ArrayList<>();
        for (String pkg : areaPackages) {
            String directory = pkg.replace('.', '/') + "/";
            scope.add("shortener-service/src/main/java/" + directory);
            scope.add("shortener-service/src/test/java/" + directory);
        }
        if (!tables.isEmpty()) {
            scope.add("shortener-service/src/main/resources/db/migration/");
        }
        if (!configuration.isEmpty()) {
            for (String fqn : configuration) {
                model.find(fqn).ifPresent(c -> scope.add(c.file()));
            }
            scope.add("shortener-service/src/main/resources/application.yml");
            scope.add("shortener-service/src/test/resources/");
        }
        if (!contractPaths.isEmpty()) {
            scope.add("specs/shortener-api.yaml");
        }
        if (!endpoints.isEmpty()) {
            scope.add(testRoot + "support/");
        }
        scope.add("docs/");
        return scope.stream().distinct().toList();
    }

    private static String simple(String fqn) {
        return fqn.substring(fqn.lastIndexOf('.') + 1);
    }

    private static String packageOf(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? "" : fqn.substring(0, dot);
    }
}
