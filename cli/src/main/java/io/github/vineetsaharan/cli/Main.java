package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.tools.BuildRunner;
import io.github.vineetsaharan.agents.tools.CommandBuildRunner;
import io.github.vineetsaharan.agents.workflow.AmbiguousReplay;
import io.github.vineetsaharan.agents.workspace.Workspace;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;

public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("--help") || args[0].equals("help")) {
            System.out.println(RunOptions.USAGE);
            return;
        }
        RunOptions options;
        try {
            options = RunOptions.parse(args);
        } catch (RunOptions.UsageException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println();
            System.err.println(RunOptions.USAGE);
            System.exit(2);
            return;
        }

        Clock clock = Clock.systemUTC();
        String runId = options.scenario().command() + "-"
                + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(clock.instant());
        Path runDirectory = options.runsDirectory().resolve(runId);
        Files.createDirectories(runDirectory);

        Function<Workspace, BuildRunner> build = options.skipBuild()
                ? workspace -> path -> new BuildResult(true, 0, "BUILD SKIPPED (operator flag --skip-build)", Duration.ZERO)
                : workspace -> CommandBuildRunner.mavenWrapper(workspace.root(), Duration.ofMinutes(15));

        Reviewer reviewer = options.autoApproveForDemo()
                ? new AutoReviewer(options.scenario() == RunOptions.Scenario.AMBIGUOUS ? AmbiguousReplay.DEMO_ANSWERS : java.util.Map.of())
                : new ConsoleReviewer(System.in, System.getProperty("user.name", "reviewer"));

        DemoRunner runner = new DemoRunner(System.out, build, clock, Sleeper.system());
        DemoRunner.Result result = switch (options.scenario()) {
            case GREENFIELD -> runner.runGreenfield(options.repository(), runDirectory, reviewer, options.approvalTimeout());
            case BROWNFIELD -> runner.runBrownfield(options.repository(), runDirectory, reviewer, options.approvalTimeout());
            case AMBIGUOUS -> runner.runAmbiguous(options.repository(), runDirectory, options.request(), reviewer, options.approvalTimeout());
        };

        System.exit(result.report().status() == RunStatus.SUCCEEDED && result.verification().valid() ? 0 : 1);
    }
}
