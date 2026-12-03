package io.github.vineetsaharan.agents.tools;

import java.time.Duration;

public record BuildResult(boolean success, int exitCode, String output, Duration duration) {
}
