package io.github.vineetsaharan.agents.analysis;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import io.github.vineetsaharan.agents.analysis.CodebaseModel.ClassInfo;
import io.github.vineetsaharan.agents.analysis.CodebaseModel.EndpointInfo;
import io.github.vineetsaharan.agents.analysis.CodebaseModel.TableInfo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Builds a {@link CodebaseModel} by parsing the Java sources and reading the Flyway migrations. Dependencies are found
 * from imports and from same-package references, resolved only against types that exist in the codebase, so library
 * classes never appear in the model. Files that do not parse are reported, not skipped: a model that silently misses a
 * file would make the impact analysis look more certain than it is.
 */
public final class CodebaseAnalyzer {

    private static final Pattern CREATE_TABLE = Pattern.compile("(?i)\\bCREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern ALTER_TABLE = Pattern.compile("(?i)\\bALTER\\s+TABLE\\s+([A-Za-z_][A-Za-z0-9_]*)");
    private static final Map<String, String> MAPPINGS = Map.of(
            "GetMapping", "GET", "PostMapping", "POST", "PutMapping", "PUT", "DeleteMapping", "DELETE",
            "PatchMapping", "PATCH", "RequestMapping", "ANY");

    private final JavaParser parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

    /** @param root a directory that contains {@code shortener-service/src/...} */
    public CodebaseModel analyze(Path root) {
        Path module = root.resolve("shortener-service");
        if (!Files.isDirectory(module.resolve("src"))) {
            throw new IllegalArgumentException("No shortener-service/src under " + root);
        }
        List<Parsed> parsed = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Path file : javaFiles(module)) {
            String relative = root.relativize(file).toString().replace('\\', '/');
            try {
                ParseResult<CompilationUnit> result = parser.parse(file);
                if (result.isSuccessful() && result.getResult().isPresent()) {
                    parsed.add(new Parsed(relative, result.getResult().get()));
                } else {
                    failures.add(relative + ": " + result.getProblems());
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read " + file, e);
            }
        }
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Could not parse " + failures.size() + " file(s): " + failures);
        }

        Map<String, String> knownFqns = new LinkedHashMap<>();
        for (Parsed p : parsed) {
            for (TypeDeclaration<?> type : p.unit.getTypes()) {
                knownFqns.put(fqn(p.unit, type), type.getNameAsString());
            }
        }

        CodebaseModel model = new CodebaseModel();
        for (Parsed p : parsed) {
            for (TypeDeclaration<?> type : p.unit.getTypes()) {
                model.add(describe(p, type, knownFqns));
            }
        }
        readMigrations(module.resolve("src/main/resources/db/migration"), model);
        return model;
    }

    // ------------------------------------------------------------------ classes

    private record Parsed(String file, CompilationUnit unit) { }

    private ClassInfo describe(Parsed p, TypeDeclaration<?> type, Map<String, String> known) {
        String packageName = p.unit.getPackageDeclaration().map(pd -> pd.getNameAsString()).orElse("");
        String fqn = fqn(p.unit, type);

        Set<String> annotations = new LinkedHashSet<>();
        type.getAnnotations().forEach(a -> annotations.add(a.getNameAsString()));

        Set<String> methods = new LinkedHashSet<>();
        type.getMethods().forEach(m -> methods.add(m.getNameAsString()));

        Set<String> literals = new LinkedHashSet<>();
        p.unit.findAll(StringLiteralExpr.class).forEach(s -> literals.add(s.getValue()));

        return new ClassInfo(fqn, type.getNameAsString(), packageName, p.file, p.file.contains("/src/test/"),
                annotations, dependencies(p.unit, fqn, packageName, known), endpoints(type), methods, literals, table(type));
    }

    private static String fqn(CompilationUnit unit, TypeDeclaration<?> type) {
        String pkg = unit.getPackageDeclaration().map(pd -> pd.getNameAsString()).orElse("");
        return pkg.isEmpty() ? type.getNameAsString() : pkg + "." + type.getNameAsString();
    }

    private Set<String> dependencies(CompilationUnit unit, String self, String packageName, Map<String, String> known) {
        Map<String, String> visible = new LinkedHashMap<>();
        known.forEach((fqn, simple) -> {
            if (packageName.equals(packageOf(fqn))) {
                visible.put(simple, fqn);
            }
        });
        for (ImportDeclaration imported : unit.getImports()) {
            if (imported.isAsterisk()) {
                continue;
            }
            String original = imported.getNameAsString();
            String name = original;
            // For nested types and static imports, walk up to the top-level type that exists in the codebase.
            while (!name.isEmpty() && !known.containsKey(name)) {
                int dot = name.lastIndexOf('.');
                name = dot < 0 ? "" : name.substring(0, dot);
            }
            if (!name.isEmpty()) {
                // The name used in code is the last segment of the import: a nested type (CreateUrlRequest) or a
                // statically imported method (createCode); both belong to the top-level type that was found.
                visible.put(original.substring(original.lastIndexOf('.') + 1), name);
                visible.put(known.get(name), name);
            }
        }

        Set<String> referenced = new LinkedHashSet<>();
        unit.findAll(ClassOrInterfaceType.class).forEach(t -> referenced.add(t.getNameAsString()));
        unit.findAll(NameExpr.class).forEach(n -> referenced.add(n.getNameAsString()));
        // An unqualified call such as createCode(...) can only be a static import or a method of this class.
        unit.findAll(MethodCallExpr.class).stream().filter(call -> call.getScope().isEmpty())
                .forEach(call -> referenced.add(call.getNameAsString()));

        Set<String> result = new LinkedHashSet<>();
        for (String name : referenced) {
            String target = visible.get(name);
            if (target != null && !target.equals(self)) {
                result.add(target);
            }
        }
        return result;
    }

    private static String packageOf(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? "" : fqn.substring(0, dot);
    }

    // ------------------------------------------------------------------ endpoints and tables

    private List<EndpointInfo> endpoints(TypeDeclaration<?> type) {
        boolean controller = type.getAnnotations().stream()
                .anyMatch(a -> a.getNameAsString().equals("RestController") || a.getNameAsString().equals("Controller"));
        if (!controller) {
            return List.of();
        }
        String base = type.getAnnotationByName("RequestMapping").map(a -> firstPath(a)).orElse("");
        List<EndpointInfo> result = new ArrayList<>();
        for (MethodDeclaration method : type.getMethods()) {
            for (AnnotationExpr annotation : method.getAnnotations()) {
                String http = MAPPINGS.get(annotation.getNameAsString());
                if (http != null) {
                    result.add(new EndpointInfo(http, join(base, firstPath(annotation)), type.getNameAsString() + "#" + method.getNameAsString()));
                }
            }
        }
        return result;
    }

    private static String join(String base, String path) {
        String joined = (base + path).replaceAll("/{2,}", "/");
        return joined.isEmpty() ? "/" : joined;
    }

    private static String firstPath(AnnotationExpr annotation) {
        Expression value = null;
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            value = single.getMemberValue();
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                if (pair.getNameAsString().equals("value") || pair.getNameAsString().equals("path")) {
                    value = pair.getValue();
                }
            }
        }
        if (value instanceof ArrayInitializerExpr array && !array.getValues().isEmpty()) {
            value = array.getValues().get(0);
        }
        return value instanceof StringLiteralExpr literal ? literal.getValue() : "";
    }

    private static String table(TypeDeclaration<?> type) {
        if (type.getAnnotationByName("Entity").isEmpty()) {
            return null;
        }
        return type.getAnnotationByName("Table").map(a -> {
            if (a instanceof NormalAnnotationExpr normal) {
                for (MemberValuePair pair : normal.getPairs()) {
                    if (pair.getNameAsString().equals("name") && pair.getValue() instanceof StringLiteralExpr literal) {
                        return literal.getValue();
                    }
                }
            }
            return null;
        }).orElse(type.getNameAsString().toLowerCase(Locale.ROOT));
    }

    private void readMigrations(Path directory, CodebaseModel model) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        Map<String, List<String>> created = new LinkedHashMap<>();
        Map<String, List<String>> altered = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".sql")).sorted().toList()) {
                String name = file.getFileName().toString();
                String sql = stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher create = CREATE_TABLE.matcher(sql);
                while (create.find()) {
                    created.computeIfAbsent(create.group(1).toLowerCase(Locale.ROOT), key -> new ArrayList<>()).add(name);
                }
                Matcher alter = ALTER_TABLE.matcher(sql);
                while (alter.find()) {
                    altered.computeIfAbsent(alter.group(1).toLowerCase(Locale.ROOT), key -> new ArrayList<>()).add(name);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read migrations in " + directory, e);
        }
        Set<String> names = new LinkedHashSet<>(created.keySet());
        names.addAll(altered.keySet());
        names.forEach(table -> model.addTable(new TableInfo(table, created.getOrDefault(table, List.of()), altered.getOrDefault(table, List.of()))));
    }

    private static String stripComments(String sql) {
        return sql.lines().map(line -> {
            int comment = line.indexOf("--");
            return comment < 0 ? line : line.substring(0, comment);
        }).reduce("", (a, b) -> a + "\n" + b);
    }

    private static List<Path> javaFiles(Path module) {
        try (Stream<Path> walk = Files.walk(module.resolve("src"))) {
            return walk.filter(f -> f.toString().endsWith(".java")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list sources in " + module, e);
        }
    }
}
