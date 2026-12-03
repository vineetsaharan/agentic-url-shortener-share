package io.github.vineetsaharan.agents.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CommandBuildRunnerTest {

    @TempDir
    Path dir;

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    @Test
    void successfulCommandIsReportedWithItsOutput() throws Exception {
        BuildResult result = new CommandBuildRunner(List.of(java(), "-version"), Duration.ofSeconds(30)).run(dir);

        assertThat(result.success()).isTrue();
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).containsIgnoringCase("version");
    }

    @Test
    void failingCommandIsReportedAsFailureNotAnException() throws Exception {
        BuildResult result = new CommandBuildRunner(List.of(java(), "-notARealOption"), Duration.ofSeconds(30)).run(dir);

        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).isNotBlank();
    }

    @Test
    void commandThatExceedsTheTimeoutIsKilledAndReported() throws Exception {
        BuildResult result = new CommandBuildRunner(List.of(java(), "-version"), Duration.ofMillis(1)).run(dir);

        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.output()).startsWith("TIMED OUT");
    }
}
