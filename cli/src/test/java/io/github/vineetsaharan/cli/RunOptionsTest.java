package io.github.vineetsaharan.cli;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunOptionsTest {

    private final Path repo = TestRepository.root();

    @Test
    void defaultsAreSafe() {
        RunOptions options = RunOptions.parse(new String[] {"run", "greenfield", "--repo", repo.toString()});

        assertThat(options.autoApproveForDemo()).as("humans review by default").isFalse();
        assertThat(options.skipBuild()).isFalse();
        assertThat(options.runsDirectory()).isEqualTo(repo.resolve("runs"));
        assertThat(options.approvalTimeout()).isEqualTo(Duration.ofMinutes(60));
    }

    @Test
    void flagsAreParsed() {
        RunOptions options = RunOptions.parse(new String[] {"run", "greenfield", "--repo", repo.toString(),
                "--auto-approve-for-demo", "--skip-build", "--approval-timeout", "5", "--runs-dir", repo.resolve("out").toString()});

        assertThat(options.autoApproveForDemo()).isTrue();
        assertThat(options.skipBuild()).isTrue();
        assertThat(options.approvalTimeout()).isEqualTo(Duration.ofMinutes(5));
        assertThat(options.runsDirectory()).isEqualTo(repo.resolve("out"));
    }

    @Test
    void eachScenarioHasItsOwnCommandAndTheAmbiguousOneTakesARequest() {
        assertThat(RunOptions.parse(new String[] {"run", "brownfield", "--repo", repo.toString()}).scenario())
                .isEqualTo(RunOptions.Scenario.BROWNFIELD);
        RunOptions defaultRequest = RunOptions.parse(new String[] {"run", "ambiguous", "--repo", repo.toString()});
        RunOptions custom = RunOptions.parse(new String[] {"run", "ambiguous", "--repo", repo.toString(), "--request", "Make signup safer"});

        assertThat(defaultRequest.scenario()).isEqualTo(RunOptions.Scenario.AMBIGUOUS);
        assertThat(defaultRequest.request()).isEqualTo("Make login more secure");
        assertThat(custom.request()).isEqualTo("Make signup safer");
    }

    @Test
    void aRequestOnlyMakesSenseForTheAmbiguousScenario() {
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "brownfield", "--repo", repo.toString(), "--request", "x"}))
                .hasMessageContaining("only applies to the ambiguous scenario");
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "ambiguous", "--repo", repo.toString(), "--request", " "}))
                .hasMessageContaining("1 to 500 characters");
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "nonsense"})).hasMessageContaining("Unknown scenario");
    }

    @Test
    void badUsageGivesAClearMessage() {
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"deploy"})).isInstanceOf(RunOptions.UsageException.class);
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "greenfield", "--nope"}))
                .hasMessageContaining("Unknown option: --nope");
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "greenfield", "--repo"}))
                .hasMessageContaining("needs a value");
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "greenfield", "--repo", repo.toString(), "--approval-timeout", "soon"}))
                .hasMessageContaining("whole number");
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "greenfield", "--repo", repo.toString(), "--approval-timeout", "0"}))
                .hasMessageContaining("at least 1");
    }

    @Test
    void aFolderThatIsNotTheRepositoryIsRejectedBeforeAnythingRuns() {
        assertThatThrownBy(() -> RunOptions.parse(new String[] {"run", "greenfield", "--repo", repo.resolve("docs").toString()}))
                .isInstanceOf(RunOptions.UsageException.class).hasMessageContaining("not the repository root");
    }
}
