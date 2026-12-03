package io.github.vineetsaharan.agents.analysis;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the analyzer learned about a codebase: its types, who depends on whom, the HTTP endpoints it serves, the entities
 * and tables it persists, and the migrations that built the schema. It is a model of the code as it is, built from the
 * source files themselves; nothing in it is guessed by a language model.
 */
public final class CodebaseModel {

    public record EndpointInfo(String httpMethod, String path, String handler) {
        @Override
        public String toString() {
            return httpMethod + " " + path + " -> " + handler;
        }
    }

    /**
     * @param file         path relative to the codebase root, with forward slashes
     * @param dependsOn    fully qualified names of other project types this one uses
     * @param stringLiterals every string literal in the file, used to find code that calls an endpoint by its path
     */
    public record ClassInfo(String fqn, String simpleName, String packageName, String file, boolean test,
                            Set<String> annotations, Set<String> dependsOn, List<EndpointInfo> endpoints,
                            Set<String> methods, Set<String> stringLiterals, String tableName) {

        /** The collections are copied, in the order given, so what was learned about a class cannot be changed afterwards. */
        public ClassInfo {
            annotations = Collections.unmodifiableSet(new LinkedHashSet<>(annotations));
            dependsOn = Collections.unmodifiableSet(new LinkedHashSet<>(dependsOn));
            endpoints = List.copyOf(endpoints);
            methods = Collections.unmodifiableSet(new LinkedHashSet<>(methods));
            stringLiterals = Collections.unmodifiableSet(new LinkedHashSet<>(stringLiterals));
        }

        public boolean isEntity() {
            return annotations.contains("Entity");
        }

        public boolean isConfigurationProperties() {
            return annotations.contains("ConfigurationProperties");
        }
    }

    /** A table seen in a migration, and which migrations created or altered it. */
    public record TableInfo(String name, List<String> createdBy, List<String> alteredBy) {

        public TableInfo {
            createdBy = List.copyOf(createdBy);
            alteredBy = List.copyOf(alteredBy);
        }
    }

    private final Map<String, ClassInfo> classes = new LinkedHashMap<>();
    private final Map<String, TableInfo> tables = new LinkedHashMap<>();

    void add(ClassInfo info) {
        classes.put(info.fqn(), info);
    }

    void addTable(TableInfo table) {
        tables.put(table.name(), table);
    }

    public Collection<ClassInfo> classes() {
        return classes.values();
    }

    public Optional<ClassInfo> find(String fqn) {
        return Optional.ofNullable(classes.get(fqn));
    }

    public Collection<TableInfo> tables() {
        return tables.values();
    }

    public List<ClassInfo> mainClasses() {
        return classes.values().stream().filter(c -> !c.test()).toList();
    }

    public List<ClassInfo> testClasses() {
        return classes.values().stream().filter(ClassInfo::test).toList();
    }

    public Set<String> mainPackages() {
        Set<String> packages = new TreeSet<>();
        mainClasses().forEach(c -> packages.add(c.packageName()));
        return packages;
    }

    /** Types that use {@code fqn} directly. */
    public Set<String> dependentsOf(String fqn) {
        Set<String> result = new LinkedHashSet<>();
        for (ClassInfo candidate : classes.values()) {
            if (candidate.dependsOn().contains(fqn)) {
                result.add(candidate.fqn());
            }
        }
        return result;
    }

    /** Types that use any of {@code seeds}, directly or through other types, not including the seeds themselves. */
    public Set<String> transitiveDependentsOf(Collection<String> seeds) {
        Set<String> reached = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>(seeds);
        Set<String> origin = new LinkedHashSet<>(seeds);
        while (!queue.isEmpty()) {
            for (String dependent : dependentsOf(queue.poll())) {
                if (!origin.contains(dependent) && reached.add(dependent)) {
                    queue.add(dependent);
                }
            }
        }
        return reached;
    }
}
