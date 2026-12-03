package io.github.vineetsaharan.agents.workspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceTest {

    @TempDir
    Path dir;

    private Workspace workspace;

    @BeforeEach
    void setUp() {
        workspace = new Workspace(dir.resolve("work"), dir.resolve("snapshots"));
    }

    @Test
    void writesAndReadsFilesCreatingDirectories() {
        workspace.write("src/main/A.java", "class A { }");

        assertThat(workspace.read("src/main/A.java")).contains("class A { }");
        assertThat(workspace.read("src/main/Missing.java")).isEmpty();
        assertThat(workspace.files()).containsExactly("src/main/A.java");
    }

    @ParameterizedTest
    @ValueSource(strings = {"../escape.txt", "a/../../escape.txt", "/etc/passwd", "C:/Windows/x.txt", "c:relative.txt", "a.txt:stream", "..\\escape.txt", "", "  "})
    void pathsThatLeaveTheRootAreRejected(String path) {
        assertThatThrownBy(() -> workspace.write(path, "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> workspace.read(path)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.exists(dir.resolve("escape.txt"))).isFalse();
    }

    @Test
    void restoreBringsBackExactlyTheSnapshottedState() {
        workspace.write("keep.txt", "original");
        workspace.write("dir/edit.txt", "before");
        String snapshot = workspace.snapshot();

        workspace.write("dir/edit.txt", "after");
        workspace.write("new.txt", "added later");
        assertThat(workspace.files()).containsExactly("dir/edit.txt", "keep.txt", "new.txt");

        workspace.restore(snapshot);

        assertThat(workspace.files()).containsExactly("dir/edit.txt", "keep.txt");
        assertThat(workspace.read("dir/edit.txt")).contains("before");
        assertThat(workspace.read("keep.txt")).contains("original");
    }

    @Test
    void snapshotsLeaveOutBuildOutputSoRollbackStaysFastAndSmall() {
        workspace.write("src/A.java", "class A { }");
        workspace.write("module/target/classes/A.class", "binary-ish");
        workspace.write("target/big.jar", "binary-ish");
        workspace.write("src/targets.txt", "a file whose name merely contains the word");
        String snapshot = workspace.snapshot();

        workspace.write("src/A.java", "class A { int changed; }");
        workspace.restore(snapshot);

        assertThat(workspace.files()).containsExactly("src/A.java", "src/targets.txt");
        assertThat(workspace.read("src/A.java")).contains("class A { }");
    }

    @Test
    void snapshotOfAnEmptyWorkspaceRestoresToEmpty() {
        String empty = workspace.snapshot();
        workspace.write("a.txt", "x");

        workspace.restore(empty);

        assertThat(workspace.files()).isEmpty();
    }

    @Test
    void snapshotsAreIndependentOfEachOther() {
        workspace.write("a.txt", "one");
        String first = workspace.snapshot();
        workspace.write("a.txt", "two");
        String second = workspace.snapshot();

        workspace.restore(first);
        assertThat(workspace.read("a.txt")).contains("one");
        workspace.restore(second);
        assertThat(workspace.read("a.txt")).contains("two");
    }

    @Test
    void unknownSnapshotIdsAreRejectedIncludingTraversal() {
        assertThatThrownBy(() -> workspace.restore("nope")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> workspace.restore("../work")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void snapshotDirectoryMustLiveOutsideTheWorkspace() {
        assertThatThrownBy(() -> new Workspace(dir.resolve("w"), dir.resolve("w").resolve("snaps")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void clearEmptiesTheTreeButKeepsTheRoot() {
        workspace.write("a/b/c.txt", "x");

        workspace.clear();

        assertThat(workspace.files()).isEmpty();
        assertThat(Files.isDirectory(workspace.root())).isTrue();
    }
}
