package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.orchestrator.audit.FileAuditLog;
import io.github.vineetsaharan.orchestrator.engine.RunStatus;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

import static org.assertj.core.api.Assertions.assertThat;

/** Only what is typed after a question appears may answer it: a person cannot approve what they have not been shown. */
class TypedAheadTest {

    @TempDir
    Path temp;

    /** A keyboard whose buffer holds what has been typed and not yet read. */
    private static final class Keyboard extends InputStream {
        private final Deque<Byte> buffer = new ArrayDeque<>();

        void type(String text) {
            for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
                buffer.add(b);
            }
        }

        @Override
        public int available() {
            return buffer.size();
        }

        @Override
        public int read() {
            Byte next = buffer.poll();
            return next == null ? -1 : next & 0xff;
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            if (buffer.isEmpty()) {
                return -1;
            }
            int count = Math.min(length, buffer.size());
            for (int i = 0; i < count; i++) {
                target[offset + i] = buffer.poll();
            }
            return count;
        }
    }

    private final Keyboard keyboard = new Keyboard();
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();

    /** A screen whose person types {@code answer} each time, and only once, a prompt is on it. */
    private PrintStream screen(String answer) {
        return new PrintStream(captured, true, StandardCharsets.UTF_8) {
            @Override
            public void print(String text) {
                super.print(text);
                if (text.endsWith("> ")) {
                    keyboard.type(answer);
                }
            }
        };
    }

    private DemoRunner runner(PrintStream out) {
        return new DemoRunner(out, workspace -> path -> new BuildResult(true, 0,
                "[INFO] Tests run: 134, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS", Duration.ofSeconds(1)),
                Clock.systemUTC(), Sleeper.system());
    }

    private String console() {
        return captured.toString(StandardCharsets.UTF_8);
    }

    @Test
    void approvalsTypedBeforeTheQuestionAppearsApproveNothing() {
        keyboard.type("a\n".repeat(20));

        DemoRunner.Result result = runner(screen("s\n")).runGreenfield(TestRepository.root(), temp.resolve("run"),
                new ConsoleReviewer(keyboard, "tester"), Duration.ofSeconds(60));

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(new FileAuditLog(result.auditFile(), Clock.systemUTC()).records()).noneMatch(record -> record.type().equals("APPROVAL_GRANTED"));
        assertThat(console()).contains("Ignored 20 line(s) typed before this question appeared");
    }

    @Test
    void answersTypedAfterEachQuestionAppearsAreAccepted() {
        DemoRunner.Result result = runner(screen("a\n")).runGreenfield(TestRepository.root(), temp.resolve("run"),
                new ConsoleReviewer(keyboard, "tester"), Duration.ofSeconds(60));

        assertThat(result.report().status()).as(result.report().reason()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(console()).doesNotContain("typed before this question appeared");
    }

    @Test
    void answersToQuestionsTypedInAdvanceAreIgnoredToo() {
        keyboard.type("1\n1\n1\n1\n");

        DemoRunner.Result result = runner(screen("")).runAmbiguous(TestRepository.root(), temp.resolve("run"),
                "Make login more secure", new ConsoleReviewer(keyboard, "tester"), Duration.ofSeconds(60));

        assertThat(result.report().status()).isEqualTo(RunStatus.STOPPED);
        assertThat(result.report().reason()).contains("no terminal input available to answer clarify");
    }
}
