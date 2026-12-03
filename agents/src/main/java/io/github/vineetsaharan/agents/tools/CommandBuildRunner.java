package io.github.vineetsaharan.agents.tools;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs a fixed command in the project directory with a hard timeout. The command is chosen by the orchestrator's
 * own code, never by an agent. Output goes to a temp file so a chatty or hung process cannot block the engine,
 * and only the tail is kept.
 */
public final class CommandBuildRunner implements BuildRunner {

    private static final int MAX_OUTPUT_CHARS = 20_000;

    private final List<String> command;
    private final Duration timeout;
    private final Map<String, String> environment;

    public CommandBuildRunner(List<String> command, Duration timeout) {
        this(command, timeout, Map.of());
    }

    public CommandBuildRunner(List<String> command, Duration timeout, Map<String, String> environment) {
        this.command = List.copyOf(command);
        this.timeout = timeout;
        this.environment = Map.copyOf(environment);
    }

    /**
     * {@code mvnw verify} using the wrapper at {@code wrapperDirectory}, picking the right script for the OS. The
     * build runs on the same JDK as this process, whatever JAVA_HOME the user's shell happens to have.
     */
    public static CommandBuildRunner mavenWrapper(Path wrapperDirectory, Duration timeout) {
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        Path script = wrapperDirectory.resolve(windows ? "mvnw.cmd" : "mvnw").toAbsolutePath();
        return new CommandBuildRunner(List.of(script.toString(), "-B", "-ntp", "verify"), timeout,
                Map.of("JAVA_HOME", System.getProperty("java.home")));
    }

    @Override
    public BuildResult run(Path projectDirectory) throws IOException, InterruptedException {
        Path log = Files.createTempFile("build-", ".log");
        Instant start = Instant.now();
        try {
            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(projectDirectory.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile());
            builder.environment().putAll(environment);
            Process process = builder.start();
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                // A build tool starts child processes (Maven forks the test JVM); killing only the parent would leave them running.
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            String output = tail(readQuietly(log));
            Duration elapsed = Duration.between(start, Instant.now());
            if (!finished) {
                return new BuildResult(false, -1, "TIMED OUT after " + timeout + "\n" + output, elapsed);
            }
            int exit = process.exitValue();
            return new BuildResult(exit == 0, exit, output, elapsed);
        } finally {
            deleteQuietly(log);
        }
    }

    /** The output is evidence, but failing to read it must not hide the build's outcome. */
    private static String readQuietly(Path log) {
        try {
            return Files.readString(log, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(build output could not be read: " + e.getMessage() + ")";
        }
    }

    /**
     * On Windows a killed process can keep its output file open for a moment. Cleaning up a temporary file is never a reason
     * to lose the result that was already computed, so a failed delete is deferred to JVM exit instead of thrown.
     */
    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            file.toFile().deleteOnExit();
        }
    }

    private static String tail(String text) {
        return text.length() <= MAX_OUTPUT_CHARS ? text : "..." + text.substring(text.length() - MAX_OUTPUT_CHARS);
    }
}
