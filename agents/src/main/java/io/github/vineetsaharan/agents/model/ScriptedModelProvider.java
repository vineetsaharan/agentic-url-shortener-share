package io.github.vineetsaharan.agents.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Deterministic provider that replays prepared responses by agent role. Runs are reproducible, work offline and
 * cost nothing, and a script can deliberately return a bad answer on the first attempt to exercise retries,
 * guardrails and approvals. Every request is recorded for assertions.
 *
 * <p>Scripts come from code ({@link #on}, {@link #onAttempts}) or from a recordings directory
 * ({@link #fromDirectory}) holding {@code <role>.md} and optional {@code <role>.<attempt>.md} files.
 */
public final class ScriptedModelProvider implements ModelProvider {

    @FunctionalInterface
    public interface Script {
        ModelResponse respond(ModelRequest request) throws Exception;
    }

    private static final Pattern NUMBERED = Pattern.compile("(.+)\\.(\\d+)\\.md");

    private final Map<String, Script> scripts = new ConcurrentHashMap<>();
    private final List<ModelRequest> requests = new CopyOnWriteArrayList<>();

    public ScriptedModelProvider on(String role, Script script) {
        scripts.put(role, script);
        return this;
    }

    public ScriptedModelProvider onText(String role, String text) {
        return on(role, request -> ModelResponse.of(text));
    }

    /** Attempt n gets {@code responses[n-1]}; attempts beyond the list repeat the last response. */
    public ScriptedModelProvider onAttempts(String role, String... responses) {
        return on(role, request -> ModelResponse.of(responses[Math.min(request.attempt(), responses.length) - 1]));
    }

    /** Loads every {@code <role>.md} and {@code <role>.<attempt>.md} file in {@code directory}. */
    public static ScriptedModelProvider fromDirectory(Path directory) {
        ScriptedModelProvider provider = new ScriptedModelProvider();
        Map<String, String> defaults = new ConcurrentHashMap<>();
        Map<String, Map<Integer, String>> byAttempt = new ConcurrentHashMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".md")).toList()) {
                String name = file.getFileName().toString();
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher numbered = NUMBERED.matcher(name);
                if (numbered.matches()) {
                    byAttempt.computeIfAbsent(numbered.group(1), key -> new ConcurrentHashMap<>())
                            .put(Integer.parseInt(numbered.group(2)), text);
                } else {
                    defaults.put(name.substring(0, name.length() - ".md".length()), text);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read recordings from " + directory, e);
        }
        Stream.concat(defaults.keySet().stream(), byAttempt.keySet().stream()).distinct().forEach(role ->
                provider.on(role, request -> {
                    String text = byAttempt.getOrDefault(role, Map.of()).get(request.attempt());
                    if (text == null) {
                        text = defaults.get(role);
                    }
                    if (text == null) {
                        throw new IllegalStateException("No recording for role '" + role + "' attempt " + request.attempt());
                    }
                    return ModelResponse.of(text);
                }));
        return provider;
    }

    @Override
    public ModelResponse complete(ModelRequest request) throws Exception {
        requests.add(request);
        Script script = scripts.get(request.role());
        if (script == null) {
            throw new IllegalStateException("No script for role '" + request.role() + "'");
        }
        return script.respond(request);
    }

    /** Every request received so far, in order. */
    public List<ModelRequest> requests() {
        return List.copyOf(requests);
    }

    public List<ModelRequest> requestsFor(String role) {
        return requests.stream().filter(r -> r.role().equals(role)).toList();
    }
}
