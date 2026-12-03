package io.github.vineetsaharan.api.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/**
 * Folders are held as text and resolved here against the working directory. Binding them as {@link Path} would let Spring
 * resolve a relative value such as "." against the servlet container's temporary directory instead.
 *
 * @param repository         the repository root holding {@code scenarios/baseline}, the recordings' source of truth
 * @param runsDirectory      where each run's workspace, audit log and report are written
 * @param approvalTimeout    how long a run waits for a person before it safe-stops
 * @param skipBuild          skip the sandbox build; for development and tests only, recorded in the run's build evidence
 * @param maxActiveRuns      runs allowed to be in progress at once
 * @param maxRetainedRuns    finished runs kept in memory for listing; their files stay on disk
 * @param reviewers          reviewer name to access token. Supplied through the environment, for example
 *                           {@code ORCHESTRATOR_REVIEWERS_ALICE}; the service refuses to start with none
 * @param dashboardDirectory optional folder holding the built dashboard, served at the root
 */
@ConfigurationProperties("orchestrator")
public record ApiProperties(
        @DefaultValue(".") String repository,
        @DefaultValue("runs") String runsDirectory,
        @DefaultValue("PT30M") Duration approvalTimeout,
        @DefaultValue("false") boolean skipBuild,
        @DefaultValue("2") int maxActiveRuns,
        @DefaultValue("50") int maxRetainedRuns,
        @DefaultValue Map<String, String> reviewers,
        String dashboardDirectory) {

    /** The reviewer tokens are copied, so nothing that holds the configuration can add or change one afterwards. */
    public ApiProperties {
        reviewers = Map.copyOf(reviewers);
    }

    public Path repositoryPath() {
        return absolute(repository);
    }

    public Path runsPath() {
        return absolute(runsDirectory);
    }

    /** The dashboard folder, or null when none is configured. */
    public Path dashboardPath() {
        return dashboardDirectory == null || dashboardDirectory.isBlank() ? null : absolute(dashboardDirectory);
    }

    private static Path absolute(String folder) {
        return Path.of(folder).toAbsolutePath().normalize();
    }
}
