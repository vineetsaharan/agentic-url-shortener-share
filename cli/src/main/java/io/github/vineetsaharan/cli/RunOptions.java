package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.workflow.AmbiguousReplay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Parsed command line of {@code run <scenario>}. */
public record RunOptions(Scenario scenario, Path repository, Path runsDirectory, boolean autoApproveForDemo, boolean skipBuild,
                         Duration approvalTimeout, String request) {

    public enum Scenario {
        GREENFIELD("greenfield"), BROWNFIELD("brownfield"), AMBIGUOUS("ambiguous");

        private final String command;

        Scenario(String command) {
            this.command = command;
        }

        public String command() {
            return command;
        }

        static Scenario of(String command) {
            for (Scenario scenario : values()) {
                if (scenario.command.equals(command)) {
                    return scenario;
                }
            }
            throw new UsageException("Unknown scenario '" + command + "'. Choose greenfield, brownfield or ambiguous.");
        }
    }

    public static final String USAGE = """
            Usage:
              agentic run greenfield [options]    Build the URL shortener from the requirements
              agentic run brownfield [options]    Add risk-based step-up login to the existing shortener
              agentic run ambiguous  [options]    Start from a vague request ("Make login more secure") and let the plan emerge

            Options:
              --repo <dir>                Repository root (default: current directory)
              --runs-dir <dir>            Where run folders are created (default: <repo>/runs)
              --request "<text>"          ambiguous only: the request to start from (default: "Make login more secure")
              --auto-approve-for-demo     Approve and answer everything automatically. DEMO ONLY: this is not human review
              --skip-build                Do not run Maven on the generated code (the release assessment will say so)
              --approval-timeout <min>    Minutes a human may take per approval or question (default: 60)
              --help                      Show this help
            """;

    /** Thrown for bad usage; the message is meant for the user. */
    public static final class UsageException extends RuntimeException {
        public UsageException(String message) {
            super(message);
        }
    }

    public static RunOptions parse(String[] args) {
        if (args.length < 2 || !args[0].equals("run")) {
            throw new UsageException("Expected: run <greenfield|brownfield|ambiguous>");
        }
        Scenario scenario = Scenario.of(args[1]);
        Path repo = Path.of("").toAbsolutePath();
        Path runs = null;
        String request = null;
        boolean auto = false;
        boolean skipBuild = false;
        long minutes = 60;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--repo" -> repo = Path.of(value(args, ++i, "--repo")).toAbsolutePath();
                case "--runs-dir" -> runs = Path.of(value(args, ++i, "--runs-dir")).toAbsolutePath();
                case "--request" -> request = value(args, ++i, "--request");
                case "--auto-approve-for-demo" -> auto = true;
                case "--skip-build" -> skipBuild = true;
                case "--approval-timeout" -> {
                    try {
                        minutes = Long.parseLong(value(args, ++i, "--approval-timeout"));
                    } catch (NumberFormatException e) {
                        throw new UsageException("--approval-timeout needs a whole number of minutes");
                    }
                    if (minutes < 1) {
                        throw new UsageException("--approval-timeout must be at least 1 minute");
                    }
                }
                default -> throw new UsageException("Unknown option: " + args[i]);
            }
        }
        if (request != null) {
            if (scenario != Scenario.AMBIGUOUS) {
                throw new UsageException("--request only applies to the ambiguous scenario");
            }
            if (request.isBlank() || request.length() > 500) {
                throw new UsageException("--request must be 1 to 500 characters");
            }
        }
        if (!Files.isRegularFile(repo.resolve("shortener-service/pom.xml")) || !Files.isRegularFile(repo.resolve("specs/shortener-api.yaml"))
                || !Files.isRegularFile(repo.resolve("scenarios/baseline/shortener-service/pom.xml"))) {
            throw new UsageException("'" + repo + "' is not the repository root (needs shortener-service/, specs/ and scenarios/baseline/). Use --repo.");
        }
        return new RunOptions(scenario, repo, runs == null ? repo.resolve("runs") : runs, auto, skipBuild, Duration.ofMinutes(minutes),
                request == null ? AmbiguousReplay.VAGUE_REQUEST : request);
    }

    private static String value(String[] args, int index, String option) {
        if (index >= args.length) {
            throw new UsageException(option + " needs a value");
        }
        return args[index];
    }
}
