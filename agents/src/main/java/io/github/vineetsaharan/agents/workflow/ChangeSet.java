package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.artifact.ArtifactBlocks.Block;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The difference between two trees of the same product: what a brownfield change adds and modifies. Deleting a file is
 * rejected, because the workflow has no governed way to delete yet, and a silent omission would look like a smaller change.
 */
public final class ChangeSet {

    private static final Set<String> SKIPPED = Set.of("target", "data", "logs");
    private static final Set<String> ROOTS = Set.of("shortener-service", "specs");

    public record Change(String name, String content, boolean added) { }

    private final List<Change> changes;
    private final int unchanged;

    private ChangeSet(List<Change> changes, int unchanged) {
        this.changes = List.copyOf(changes);
        this.unchanged = unchanged;
    }

    /** @param before the baseline tree; @param after the changed tree. Both contain {@code shortener-service/} and {@code specs/}. */
    public static ChangeSet between(Path before, Path after) {
        TreeMap<String, String> was = read(before);
        TreeMap<String, String> now = read(after);

        Set<String> deleted = new TreeSet<>(was.keySet());
        deleted.removeAll(now.keySet());
        if (!deleted.isEmpty()) {
            throw new IllegalStateException("The change deletes files, which the workflow cannot yet do under governance: " + deleted);
        }

        List<Change> result = new ArrayList<>();
        int same = 0;
        for (var entry : now.entrySet()) {
            String old = was.get(entry.getKey());
            if (old == null) {
                result.add(new Change(entry.getKey(), entry.getValue(), true));
            } else if (!old.equals(entry.getValue())) {
                result.add(new Change(entry.getKey(), entry.getValue(), false));
            } else {
                same++;
            }
        }
        result.sort(Comparator.comparing(Change::name));
        return new ChangeSet(result, same);
    }

    public List<Change> changes() {
        return changes;
    }

    public int unchangedFiles() {
        return unchanged;
    }

    public List<Block> asBlocks(java.util.function.Predicate<String> filter) {
        return changes.stream().filter(c -> filter.test(c.name())).map(c -> new Block(c.name(), c.content())).toList();
    }

    private static TreeMap<String, String> read(Path root) {
        TreeMap<String, String> files = new TreeMap<>();
        for (String top : ROOTS) {
            Path base = root.resolve(top);
            if (!Files.isDirectory(base)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(base)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    Path relative = root.relativize(file);
                    if (relative.getNameCount() > 2 && SKIPPED.contains(relative.getName(1).toString())) {
                        continue;
                    }
                    files.put(relative.toString().replace('\\', '/'),
                            Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n"));
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read " + base, e);
            }
        }
        return files;
    }
}
