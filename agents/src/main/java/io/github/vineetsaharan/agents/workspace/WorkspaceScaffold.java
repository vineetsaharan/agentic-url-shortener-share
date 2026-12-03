package io.github.vineetsaharan.agents.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Prepares a workspace so generated code can actually be built: a parent POM and the Maven wrapper. These come
 * from the orchestrator's own repository, not from an agent, and are installed before the run starts, so the
 * pre-assembly snapshot used for rollback already contains them.
 *
 * <p>The scaffold POM is derived from the repository's parent POM with the module list reduced to the one module
 * the agents generate, so there is no second copy of the build configuration to keep in sync.
 */
public final class WorkspaceScaffold {

    static final String GENERATED_MODULE = "shortener-service";
    private static final List<String> WRAPPER_FILES = List.of(
            "mvnw", "mvnw.cmd", ".mvn/wrapper/maven-wrapper.properties");

    private WorkspaceScaffold() {
    }

    public static void install(Workspace workspace, Path repositoryRoot) {
        try {
            String parentPom = Files.readString(repositoryRoot.resolve("pom.xml"), StandardCharsets.UTF_8);
            workspace.write("pom.xml", singleModule(parentPom));
            for (String file : WRAPPER_FILES) {
                Path source = repositoryRoot.resolve(file);
                Path target = workspace.resolve(file);
                Files.createDirectories(target.getParent());
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                if (file.equals("mvnw")) {
                    target.toFile().setExecutable(true);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot install the workspace scaffold from " + repositoryRoot, e);
        }
    }

    static String singleModule(String parentPom) {
        if (!parentPom.contains("<modules>")) {
            throw new IllegalArgumentException("Parent POM has no <modules> section to reduce");
        }
        return parentPom.replaceFirst("(?s)<modules>.*?</modules>",
                "<modules>\n        <module>" + GENERATED_MODULE + "</module>\n    </modules>");
    }
}
