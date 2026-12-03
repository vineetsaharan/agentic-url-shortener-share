package io.github.vineetsaharan.agents.artifact;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArtifactBlocksTest {

    @Test
    void parsesMultipleBlocksPreservingContentExactly() {
        String text = "===ARTIFACT: docs/a.md===\nline one\n\nline three\n===END===\n"
                + "===ARTIFACT: src/B.java===\nclass B { }\n===END===\n";

        List<ArtifactBlocks.Block> blocks = ArtifactBlocks.parse(text);

        assertThat(blocks).containsExactly(
                new ArtifactBlocks.Block("docs/a.md", "line one\n\nline three"),
                new ArtifactBlocks.Block("src/B.java", "class B { }"));
    }

    @Test
    void commentaryOutsideBlocksIsIgnored() {
        String text = "Sure! Here is the design.\n\n===ARTIFACT: design-doc===\ncontent\n===END===\nHope that helps!";

        assertThat(ArtifactBlocks.parse(text)).containsExactly(new ArtifactBlocks.Block("design-doc", "content"));
    }

    @Test
    void formatAndParseRoundTrip() {
        List<ArtifactBlocks.Block> original = List.of(
                new ArtifactBlocks.Block("a", "x\ny"),
                new ArtifactBlocks.Block("b", ""),
                new ArtifactBlocks.Block("c/d.txt", "  indented\n"));

        assertThat(ArtifactBlocks.parse(ArtifactBlocks.format(original))).isEqualTo(
                List.of(new ArtifactBlocks.Block("a", "x\ny"),
                        new ArtifactBlocks.Block("b", ""),
                        new ArtifactBlocks.Block("c/d.txt", "  indented\n")));
    }

    @Test
    void windowsLineEndingsAreAccepted() {
        assertThat(ArtifactBlocks.parse("===ARTIFACT: a===\r\nx\r\n===END===\r\n"))
                .containsExactly(new ArtifactBlocks.Block("a", "x"));
    }

    @Test
    void responseWithoutBlocksIsAnError() {
        assertThatThrownBy(() -> ArtifactBlocks.parse("I could not do that."))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no ===ARTIFACT");
    }

    @Test
    void unterminatedBlockIsAnError() {
        assertThatThrownBy(() -> ArtifactBlocks.parse("===ARTIFACT: a===\nx\n"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'a' was not closed");
    }

    @Test
    void blockStartedInsideAnotherBlockIsAnError() {
        assertThatThrownBy(() -> ArtifactBlocks.parse("===ARTIFACT: a===\nx\n===ARTIFACT: b===\ny\n===END==="))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'a' was not closed");
    }

    @Test
    void duplicateNamesAreAnError() {
        assertThatThrownBy(() -> ArtifactBlocks.parse(
                "===ARTIFACT: a===\nx\n===END===\n===ARTIFACT: a===\ny\n===END==="))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Duplicate artifact block 'a'");
    }
}
