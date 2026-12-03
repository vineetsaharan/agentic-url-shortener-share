package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** What a person types at the approval prompt must mean exactly what it says. */
class ConsoleCommandTest {

    @TempDir
    Path temp;

    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(captured, true, StandardCharsets.UTF_8);

    private DemoRunner.Result runTyping(String keystrokes) {
        DemoRunner runner = new DemoRunner(out, workspace -> path -> new BuildResult(true, 0,
                "[INFO] Tests run: 134, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS", Duration.ofSeconds(1)),
                Clock.systemUTC(), Sleeper.system());
        ConsoleReviewer reviewer = ConsoleReviewer.scripted(new ByteArrayInputStream(keystrokes.getBytes(StandardCharsets.UTF_8)), "tester");
        return runner.runGreenfield(TestRepository.root(), temp.resolve("run"), reviewer, Duration.ofSeconds(60));
    }

    @Test
    void aCharacterThatOnlyLooksLikeSIsNotTheStopCommand() {
        // U+017F, the long s, equals "s" under equalsIgnoreCase. It must be treated as an unknown command, not stop the run.
        DemoRunner.Result result = runTyping("ſ\n" + "a\n".repeat(20));

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(captured.toString(StandardCharsets.UTF_8)).contains("Type a, r, s, or v followed by an artifact number.");
    }

    @Test
    void capitalLettersStillWorkAsCommands() {
        DemoRunner.Result result = runTyping("A\n".repeat(20));

        assertThat(result.report().status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void aCapitalSStillStopsTheRun() {
        DemoRunner.Result result = runTyping("S\n");

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
    }
}
