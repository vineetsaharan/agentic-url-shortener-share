package io.github.vineetsaharan.orchestrator.run;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static io.github.vineetsaharan.orchestrator.run.NodeState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkflowRunTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);

    private WorkflowRun run;
    private List<TransitionEvent> events;

    private static NodeId id(String value) {
        return NodeId.of(value);
    }

    @BeforeEach
    void setUp() {
        WorkflowGraph graph = WorkflowGraph.builder()
                .node("requirements", "Clarify requirements", false)
                .node("design", "Design", false, "requirements")
                .node("api", "Implement API", false, "design")
                .node("analytics", "Implement analytics", false, "design")
                .node("integration", "Integrate and test", false, "api", "analytics")
                .build();
        run = new WorkflowRun("run-1", graph, CLOCK);
        events = new ArrayList<>();
        run.addListener(events::add);
    }

    private void complete(String node) {
        run.transition(id(node), RUNNING, "start");
        run.transition(id(node), SUCCEEDED, "done");
    }

    @Test
    void everyNodeStartsPending() {
        assertThat(run.snapshot().values()).containsOnly(PENDING);
        assertThat(run.isFinished()).isFalse();
    }

    @Test
    void onlyRootsAreReadyAtTheStart() {
        assertThat(run.promoteReady()).containsExactly(id("requirements"));
        assertThat(run.stateOf(id("design"))).isEqualTo(PENDING);
    }

    @Test
    void parallelPathsFanOutTogetherAfterTheirSharedDependency() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        complete("design");

        assertThat(run.promoteReady()).containsExactlyInAnyOrder(id("api"), id("analytics"));
    }

    @Test
    void joinWaitsForEveryBranch() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        complete("design");
        run.promoteReady();
        complete("api");

        assertThat(run.promoteReady()).isEmpty();
        assertThat(run.stateOf(id("integration"))).isEqualTo(PENDING);

        run.transition(id("analytics"), RUNNING, "start");
        run.transition(id("analytics"), SUCCEEDED, "done");

        assertThat(run.promoteReady()).containsExactly(id("integration"));
    }

    @Test
    void skippedDependencySatisfiesItsDependents() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        complete("design");
        run.promoteReady();
        run.transition(id("api"), SKIPPED, "optional branch");
        complete("analytics");

        assertThat(run.promoteReady()).containsExactly(id("integration"));
    }

    @Test
    void failedDependencyBlocksDependents() {
        run.promoteReady();
        run.transition(id("requirements"), RUNNING, "start");
        run.transition(id("requirements"), FAILED, "agent error");

        assertThat(run.promoteReady()).isEmpty();
        assertThat(run.stateOf(id("design"))).isEqualTo(PENDING);
    }

    @Test
    void illegalTransitionIsRejectedAndStateIsUnchanged() {
        assertThatThrownBy(() -> run.transition(id("design"), SUCCEEDED, "skipping ahead"))
                .isInstanceOf(IllegalTransitionException.class)
                .hasMessageContaining("PENDING -> SUCCEEDED");
        assertThat(run.stateOf(id("design"))).isEqualTo(PENDING);
        assertThat(events).isEmpty();
    }

    @Test
    void unknownNodeIsRejected() {
        assertThatThrownBy(() -> run.stateOf(id("ghost"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void upstreamChangeMarksFinishedDownstreamWorkStaleAndLeavesUnstartedWorkAlone() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        complete("design");
        run.promoteReady();
        complete("api");
        run.transition(id("analytics"), RUNNING, "start");

        var invalidated = run.invalidateDownstream(id("design"), "design revised after rejection");

        assertThat(invalidated).containsExactlyInAnyOrder(id("api"), id("analytics"));
        assertThat(run.stateOf(id("api"))).isEqualTo(STALE);
        assertThat(run.stateOf(id("analytics"))).isEqualTo(STALE);
        assertThat(run.stateOf(id("integration"))).isEqualTo(PENDING);
        assertThat(run.stateOf(id("design"))).isEqualTo(SUCCEEDED);
    }

    @Test
    void staleNodesReRunOnceTheirDependenciesAreSatisfiedAgain() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        complete("design");
        run.promoteReady();
        complete("api");
        complete("analytics");
        run.promoteReady();
        complete("integration");
        assertThat(run.isSuccessful()).isTrue();

        run.invalidateDownstream(id("design"), "design changed");
        assertThat(run.isFinished()).isFalse();
        assertThat(run.promoteReady()).containsExactlyInAnyOrder(id("api"), id("analytics"));
        assertThat(run.stateOf(id("integration"))).isEqualTo(STALE);

        complete("api");
        complete("analytics");
        assertThat(run.promoteReady()).containsExactly(id("integration"));
    }

    @Test
    void safeStopCancelsEverythingThatIsNotFinished() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        run.transition(id("design"), RUNNING, "start");

        var cancelled = run.cancelAll("kill switch");

        assertThat(cancelled).containsExactlyInAnyOrder(id("design"), id("api"), id("analytics"), id("integration"));
        assertThat(run.stateOf(id("requirements"))).isEqualTo(SUCCEEDED);
        assertThat(run.isFinished()).isTrue();
        assertThat(run.isSuccessful()).isFalse();
    }

    @Test
    void cancelNotStartedLeavesFailedAndRunningNodesAlone() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        run.transition(id("design"), RUNNING, "start");
        run.transition(id("design"), FAILED, "agent error");

        var cancelled = run.cancelNotStarted("halted");

        assertThat(cancelled).containsExactlyInAnyOrder(id("api"), id("analytics"), id("integration"));
        assertThat(run.stateOf(id("design"))).isEqualTo(FAILED);
        assertThat(run.stateOf(id("requirements"))).isEqualTo(SUCCEEDED);
    }

    @Test
    void failedNodeCanRetryThenSucceed() {
        run.promoteReady();
        run.transition(id("requirements"), RUNNING, "attempt 1");
        run.transition(id("requirements"), FAILED, "timeout");
        run.transition(id("requirements"), RETRYING, "retry 1 of 3");
        run.transition(id("requirements"), RUNNING, "attempt 2");
        run.transition(id("requirements"), SUCCEEDED, "done");

        assertThat(run.promoteReady()).containsExactly(id("design"));
    }

    @Test
    void everyTransitionIsReportedInOrderWithTimestampAndReason() {
        run.promoteReady();
        run.transition(id("requirements"), RUNNING, "start");

        assertThat(events).hasSize(2);
        TransitionEvent first = events.get(0);
        assertThat(first.runId()).isEqualTo("run-1");
        assertThat(first.nodeId()).isEqualTo(id("requirements"));
        assertThat(first.from()).isEqualTo(PENDING);
        assertThat(first.to()).isEqualTo(READY);
        assertThat(first.at()).isEqualTo(Instant.parse("2026-10-24T12:00:00Z"));
        assertThat(first.reason()).isEqualTo("dependencies satisfied");
        assertThat(events.get(1).to()).isEqualTo(RUNNING);
    }

    @Test
    void completeRunIsFinishedAndSuccessful() {
        run.promoteReady();
        complete("requirements");
        run.promoteReady();
        complete("design");
        run.promoteReady();
        complete("api");
        complete("analytics");
        run.promoteReady();
        complete("integration");

        assertThat(run.isFinished()).isTrue();
        assertThat(run.isSuccessful()).isTrue();
    }
}
