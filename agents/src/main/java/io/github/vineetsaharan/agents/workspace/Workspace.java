package io.github.vineetsaharan.agents.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The sandbox directory where generated files are materialised and built. Nothing outside the root can be
 * written or read through it, and the whole tree can be snapshotted and restored, which is how a failed node
 * is rolled back.
 */
public final class Workspace {

    private final Path root;
    private final Path snapshotDir;

    /**
     * @param root        the sandbox directory; created if missing
     * @param snapshotDir where snapshots are kept; must not be inside {@code root}
     */
    public Workspace(Path root, Path snapshotDir) {
        this.root = root.toAbsolutePath().normalize();
        this.snapshotDir = snapshotDir.toAbsolutePath().normalize();
        if (this.snapshotDir.startsWith(this.root)) {
            throw new IllegalArgumentException("Snapshot directory must be outside the workspace root");
        }
        createDirectories(this.root);
        createDirectories(this.snapshotDir);
    }

    public Path root() {
        return root;
    }

    /** Resolves a relative path inside the root, rejecting anything that would leave it. */
    public Path resolve(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("Path must not be blank");
        }
        // A colon means a drive ("C:/x") or an NTFS stream ("a.txt:s"). Both are meaningless in a repository path and, on Windows,
        // can reach outside the root; refusing them everywhere keeps the rule the same whichever OS applies the files.
        if (relativePath.indexOf(':') >= 0) {
            throw new IllegalArgumentException("Path escapes the workspace: " + relativePath);
        }
        Path resolved = root.resolve(relativePath.replace('\\', '/')).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IllegalArgumentException("Path escapes the workspace: " + relativePath);
        }
        return resolved;
    }

    public void write(String relativePath, String content) {
        Path target = resolve(relativePath);
        try {
            createDirectories(target.getParent());
            Files.writeString(target, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + relativePath, e);
        }
    }

    public Optional<String> read(String relativePath) {
        Path target = resolve(relativePath);
        if (!Files.isRegularFile(target)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(target, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + relativePath, e);
        }
    }

    /** All regular files under the root, as sorted forward-slash relative paths. */
    public List<String> files() {
        return listFiles(root);
    }

    /**
     * Copies the current tree aside and returns an id for {@link #restore}. Build output ({@code target/} folders) is
     * left out: it is large, reproducible, and not part of what a rollback needs to bring back.
     */
    public String snapshot() {
        String id = UUID.randomUUID().toString();
        copyTree(root, snapshotDir.resolve(id), true);
        return id;
    }

    /** Replaces the whole tree with the snapshot's contents. */
    public void restore(String snapshotId) {
        Path snapshot = snapshotDir.resolve(snapshotId).normalize();
        if (!snapshot.startsWith(snapshotDir) || !Files.isDirectory(snapshot)) {
            throw new IllegalArgumentException("Unknown snapshot: " + snapshotId);
        }
        clear();
        copyTree(snapshot, root, false);
    }

    /** Deletes everything inside the root, keeping the root itself. */
    public void clear() {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(root)) {
                    Files.delete(path);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot clear workspace", e);
        }
    }

    private static List<String> listFiles(Path base) {
        try (Stream<Path> walk = Files.walk(base)) {
            return walk.filter(Files::isRegularFile)
                    .map(path -> base.relativize(path).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list " + base, e);
        }
    }

    private static void copyTree(Path from, Path to, boolean skipBuildOutput) {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path relative = from.relativize(source);
                if (skipBuildOutput && isBuildOutput(relative)) {
                    continue;
                }
                Path target = to.resolve(relative.toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot copy " + from + " to " + to, e);
        }
    }

    private static boolean isBuildOutput(Path relative) {
        for (Path part : relative) {
            if (part.toString().equals("target")) {
                return true;
            }
        }
        return false;
    }

    private static void createDirectories(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create " + dir, e);
        }
    }
}
