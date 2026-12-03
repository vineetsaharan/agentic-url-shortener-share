package io.github.vineetsaharan.orchestrator.graph;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkflowGraphTest {

    private static NodeId id(String value) {
        return NodeId.of(value);
    }

    /** requirements -> design -> {api, analytics} -> integration */
    private static WorkflowGraph diamond() {
        return WorkflowGraph.builder()
                .node("requirements", "Clarify requirements", false)
                .node("design", "Design", false, "requirements")
                .node("api", "Implement API", false, "design")
                .node("analytics", "Implement analytics", false, "design")
                .node("integration", "Integrate and test", false, "api", "analytics")
                .build();
    }

    @Test
    void topologicalOrderPlacesEveryNodeAfterItsDependencies() {
        WorkflowGraph graph = diamond();

        List<NodeId> order = graph.topologicalOrder();

        assertThat(order).hasSize(5);
        for (NodeId node : order) {
            for (NodeId dep : graph.dependenciesOf(node)) {
                assertThat(order.indexOf(dep)).isLessThan(order.indexOf(node));
            }
        }
    }

    @Test
    void topologicalOrderIsDeterministic() {
        assertThat(diamond().topologicalOrder()).isEqualTo(diamond().topologicalOrder());
    }

    @Test
    void rootsAreNodesWithoutDependencies() {
        assertThat(diamond().roots()).containsExactly(id("requirements"));
    }

    @Test
    void dependentsAreTheDirectConsumersOfANode() {
        assertThat(diamond().dependentsOf(id("design"))).containsExactlyInAnyOrder(id("api"), id("analytics"));
        assertThat(diamond().dependentsOf(id("integration"))).isEmpty();
    }

    @Test
    void downstreamIncludesTransitiveConsumersInTopologicalOrder() {
        WorkflowGraph graph = diamond();

        List<NodeId> downstream = graph.downstreamOf(id("design"));

        assertThat(downstream).containsExactlyInAnyOrder(id("api"), id("analytics"), id("integration"));
        assertThat(downstream.indexOf(id("integration"))).isEqualTo(2);
        assertThat(graph.downstreamOf(id("integration"))).isEmpty();
    }

    @Test
    void rejectsDuplicateIds() {
        assertThatThrownBy(() -> WorkflowGraph.builder()
                .node("a", "first", false)
                .node("a", "second", false))
                .isInstanceOf(InvalidGraphException.class)
                .hasMessageContaining("Duplicate node id: a");
    }

    @Test
    void rejectsUnknownDependency() {
        assertThatThrownBy(() -> WorkflowGraph.builder()
                .node("a", "needs ghost", false, "ghost")
                .build())
                .isInstanceOf(InvalidGraphException.class)
                .hasMessageContaining("unknown node ghost");
    }

    @Test
    void rejectsSelfDependency() {
        assertThatThrownBy(() -> WorkflowGraph.builder()
                .node("a", "loops on itself", false, "a")
                .build())
                .isInstanceOf(InvalidGraphException.class)
                .hasMessageContaining("depends on itself");
    }

    @Test
    void rejectsCycles() {
        assertThatThrownBy(() -> WorkflowGraph.builder()
                .node("a", "a", false, "c")
                .node("b", "b", false, "a")
                .node("c", "c", false, "b")
                .node("ok", "unrelated", false)
                .build())
                .isInstanceOf(InvalidGraphException.class)
                .hasMessageContaining("cycle")
                .hasMessageContaining("a")
                .hasMessageContaining("b")
                .hasMessageContaining("c");
    }

    @Test
    void rejectsEmptyGraph() {
        assertThatThrownBy(() -> WorkflowGraph.builder().build())
                .isInstanceOf(InvalidGraphException.class);
    }

    @Test
    void lookupOfUnknownNodeFailsClearly() {
        assertThatThrownBy(() -> diamond().node(id("nope")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nope");
    }

    @Test
    void blankNodeIdIsRejected() {
        assertThatThrownBy(() -> NodeId.of(" ")).isInstanceOf(IllegalArgumentException.class);
    }
}
