package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.orchestrator.util.Hashing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Puts the existing system into the workspace before a brownfield run, the way a developer checks out a repository
 * before changing it. The files come from the frozen baseline, not from an agent. A manifest of what was installed, with
 * content hashes, is returned so the run can cite exactly which version of each file the change started from.
 */
public final class BaselineInstaller {

    private static final List<String> ROOTS = List.of("shortener-service", "specs");
    private static final Set<String> SKIPPED = Set.of("target", "data", "logs");

    private BaselineInstaller() {
    }

    /** @return a markdown manifest: one line per installed file with a short content hash */
    public static String install(Workspace workspace, Path baselineRoot) {
        StringBuilder manifest = new StringBuilder("# Baseline manifest\n\nThe system as it was when the change started.\n\n");
        int count = 0;
        for (String top : ROOTS) {
            Path base = baselineRoot.resolve(top);
            if (!Files.isDirectory(base)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(base)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    Path relative = baselineRoot.relativize(file);
                    if (relative.getNameCount() > 2 && SKIPPED.contains(relative.getName(1).toString())) {
                        continue;
                    }
                    String name = relative.toString().replace('\\', '/');
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    workspace.write(name, content);
                    manifest.append("- ").append(name).append("  sha256:").append(Hashing.sha256Hex(content.replace("\r\n", "\n")), 0, 12).append('\n');
                    count++;
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot install the baseline from " + base, e);
            }
        }
        if (count == 0) {
            throw new IllegalStateException("The baseline at " + baselineRoot + " contains no files");
        }
        return manifest.toString();
    }
}
