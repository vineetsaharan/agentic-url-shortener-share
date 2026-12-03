package io.github.vineetsaharan.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiPropertiesTest {

    private static ApiProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bind("orchestrator", ApiProperties.class).get();
    }

    /** Relative folders must mean "relative to where the service was started", not to the servlet container's scratch folder. */
    @Test
    void relativeFoldersResolveAgainstTheWorkingDirectory() {
        ApiProperties properties = bind(Map.of("orchestrator.repository", ".", "orchestrator.runs-directory", "runs",
                "orchestrator.dashboard-directory", "dashboard/dist"));

        Path cwd = Path.of("").toAbsolutePath().normalize();
        assertThat(properties.repositoryPath()).isEqualTo(cwd);
        assertThat(properties.runsPath()).isEqualTo(cwd.resolve("runs"));
        assertThat(properties.dashboardPath()).isEqualTo(cwd.resolve("dashboard/dist"));
    }

    @Test
    void defaultsAreSafeAndNoDashboardMeansNoStaticFiles() {
        ApiProperties properties = bind(Map.of("orchestrator.reviewers.alice", "alice-token-0123456789"));

        assertThat(properties.maxActiveRuns()).isEqualTo(2);
        assertThat(properties.skipBuild()).isFalse();
        assertThat(properties.dashboardPath()).isNull();
        assertThat(properties.reviewers()).containsOnlyKeys("alice");
    }
}
