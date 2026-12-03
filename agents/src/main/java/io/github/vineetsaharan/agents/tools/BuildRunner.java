package io.github.vineetsaharan.agents.tools;

import java.nio.file.Path;

/** Builds and tests the generated project. Real builds run a process; tests substitute a fake. */
public interface BuildRunner {

    BuildResult run(Path projectDirectory) throws Exception;
}
