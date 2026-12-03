package io.github.vineetsaharan.agents.workflow;

import java.nio.file.Files;
import java.nio.file.Path;

/** Finds the repository root from wherever the tests run (module directory under Maven, repo root in an IDE). */
public final class RepositoryLocator {

    private RepositoryLocator() {
    }

    public static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("shortener-service/pom.xml")) && Files.isRegularFile(dir.resolve("specs/shortener-api.yaml"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot find the repository root from " + Path.of("").toAbsolutePath());
    }
}
