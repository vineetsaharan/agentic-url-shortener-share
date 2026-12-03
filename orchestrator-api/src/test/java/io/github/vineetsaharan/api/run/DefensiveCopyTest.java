package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.api.config.ApiProperties;
import io.github.vineetsaharan.api.run.RunDtos.Answers;
import io.github.vineetsaharan.api.run.RunDtos.AuditEntry;
import io.github.vineetsaharan.api.run.RunDtos.NodeView;
import io.github.vineetsaharan.api.run.RunDtos.RunDetail;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the API hands out, and the reviewer tokens it holds, must not be changeable after the fact. */
class DefensiveCopyTest {

    private static final Instant T = Instant.parse("2026-10-24T12:00:00Z");

    @Test
    void reviewerTokensCannotBeAddedOrChangedAfterTheConfigurationIsBuilt() {
        Map<String, String> tokens = new LinkedHashMap<>();
        tokens.put("alice", "alice-token-0123456789");
        ApiProperties properties = new ApiProperties(".", "runs", Duration.ofMinutes(1), false, 1, 1, tokens, null);

        tokens.put("mallory", "stolen-token-0123456789");

        assertThat(properties.reviewers()).containsOnlyKeys("alice");
        assertThatThrownBy(() -> properties.reviewers().put("mallory", "x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aRunDetailAndItsNodesAreCopies() {
        List<String> dependsOn = new ArrayList<>(List.of("design"));
        NodeView node = new NodeView("build", "Build", dependsOn, false, "PENDING");
        List<NodeView> nodes = new ArrayList<>(List.of(node));
        RunDetail detail = new RunDetail("r", "greenfield", "RUNNING", "", T, null, false, nodes, List.of(), List.of(), 0, null, null);

        dependsOn.add("late");
        nodes.clear();

        assertThat(node.dependsOn()).containsExactly("design");
        assertThat(detail.nodes()).containsExactly(node);
        assertThatThrownBy(() -> detail.nodes().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> node.dependsOn().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void anAuditEntryKeepsItsDataInOrderAndCannotBeChanged() {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("b", "2");
        data.put("a", "1");
        AuditEntry entry = new AuditEntry(0, T, "TYPE", "node", "actor", data, "hash");

        data.put("c", "3");

        assertThat(entry.data().keySet()).containsExactly("b", "a");
        assertThatThrownBy(() -> entry.data().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aRequestWithoutAnswersStaysNullSoTheServiceCanAnswerWithA400() {
        assertThat(new Answers(null).answers()).isNull();

        Map<String, String> given = new LinkedHashMap<>(Map.of("threat", "weak passwords"));
        Answers answers = new Answers(given);
        given.put("late", "x");

        assertThat(answers.answers()).containsOnlyKeys("threat");
    }
}
