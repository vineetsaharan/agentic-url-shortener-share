package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.workspace.Workspace;

/** Chooses how a run's workspace is built; a seam so tests do not run a real Maven build. */
@FunctionalInterface
public interface BuildRunners {

    BuildRunner forWorkspace(Workspace workspace);
}
