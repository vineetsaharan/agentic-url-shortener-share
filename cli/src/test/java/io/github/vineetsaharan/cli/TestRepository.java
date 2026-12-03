package io.github.vineetsaharan.cli;

import java.nio.file.Files;
import java.nio.file.Path;

final class TestRepository {

    private TestRepository() {
    }

    static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("shortener-service/pom.xml")) && Files.isRegularFile(dir.resolve("specs/shortener-api.yaml"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot find the repository root");
    }
}
