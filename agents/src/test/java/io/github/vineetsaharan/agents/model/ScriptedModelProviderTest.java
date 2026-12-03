package io.github.vineetsaharan.agents.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScriptedModelProviderTest {

    @TempDir
    Path dir;

    private static ModelRequest request(String role, int attempt) {
        return new ModelRequest(role, "system", "task", Map.of(), List.of(), attempt, false);
    }

    @Test
    void repliesByRoleAndRecordsEveryRequest() throws Exception {
        ScriptedModelProvider provider = new ScriptedModelProvider().onText("architect", "design").onText("qa", "tests");

        assertThat(provider.complete(request("architect", 1)).content()).isEqualTo("design");
        assertThat(provider.complete(request("qa", 1)).content()).isEqualTo("tests");
        assertThat(provider.complete(request("architect", 2)).content()).isEqualTo("design");

        assertThat(provider.requests()).hasSize(3);
        assertThat(provider.requestsFor("architect")).extracting(ModelRequest::attempt).containsExactly(1, 2);
    }

    @Test
    void attemptSpecificResponsesRepeatTheLastOneBeyondTheList() throws Exception {
        ScriptedModelProvider provider = new ScriptedModelProvider().onAttempts("dev", "bad", "good");

        assertThat(provider.complete(request("dev", 1)).content()).isEqualTo("bad");
        assertThat(provider.complete(request("dev", 2)).content()).isEqualTo("good");
        assertThat(provider.complete(request("dev", 7)).content()).isEqualTo("good");
    }

    @Test
    void unknownRoleFailsClearly() {
        assertThatThrownBy(() -> new ScriptedModelProvider().complete(request("ghost", 1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("No script for role 'ghost'");
    }

    @Test
    void scriptsMaySeeTheRequestAndFail() {
        ScriptedModelProvider provider = new ScriptedModelProvider().on("dev", req -> {
            throw new IllegalStateException("model overloaded");
        });

        assertThatThrownBy(() -> provider.complete(request("dev", 1))).hasMessage("model overloaded");
    }

    @Test
    void loadsRecordingsFromADirectoryWithAttemptSpecificOverrides() throws IOException, Exception {
        Files.writeString(dir.resolve("architect.md"), "default design");
        Files.writeString(dir.resolve("dev.md"), "good code");
        Files.writeString(dir.resolve("dev.1.md"), "first try is bad");
        Files.writeString(dir.resolve("notes.txt"), "ignored");

        ScriptedModelProvider provider = ScriptedModelProvider.fromDirectory(dir);

        assertThat(provider.complete(request("architect", 3)).content()).isEqualTo("default design");
        assertThat(provider.complete(request("dev", 1)).content()).isEqualTo("first try is bad");
        assertThat(provider.complete(request("dev", 2)).content()).isEqualTo("good code");
    }

    @Test
    void roleWithOnlyNumberedRecordingsFailsForAnAttemptWithoutOne() throws IOException {
        Files.writeString(dir.resolve("dev.1.md"), "only first");

        ScriptedModelProvider provider = ScriptedModelProvider.fromDirectory(dir);

        assertThatThrownBy(() -> provider.complete(request("dev", 2)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("No recording for role 'dev' attempt 2");
    }
}
