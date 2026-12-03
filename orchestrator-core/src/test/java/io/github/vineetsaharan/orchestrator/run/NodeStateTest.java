package io.github.vineetsaharan.orchestrator.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;
import java.util.Set;

import static io.github.vineetsaharan.orchestrator.run.NodeState.*;
import static org.assertj.core.api.Assertions.assertThat;

class NodeStateTest {

    @Test
    void happyPathIsLegal() {
        assertThat(PENDING.canTransitionTo(READY)).isTrue();
        assertThat(READY.canTransitionTo(RUNNING)).isTrue();
        assertThat(RUNNING.canTransitionTo(SUCCEEDED)).isTrue();
    }

    @Test
    void approvalGateSitsBetweenRunningAndSucceeded() {
        assertThat(RUNNING.canTransitionTo(AWAITING_APPROVAL)).isTrue();
        assertThat(AWAITING_APPROVAL.canTransitionTo(SUCCEEDED)).isTrue();
        assertThat(AWAITING_APPROVAL.canTransitionTo(FAILED)).isTrue();
    }

    @Test
    void failureCanRetryOrRollBackButNotJumpToSuccess() {
        assertThat(FAILED.canTransitionTo(RETRYING)).isTrue();
        assertThat(FAILED.canTransitionTo(ROLLED_BACK)).isTrue();
        assertThat(FAILED.canTransitionTo(SUCCEEDED)).isFalse();
        assertThat(RETRYING.canTransitionTo(RUNNING)).isTrue();
    }

    @Test
    void succeededNodeCanOnlyBecomeStale() {
        assertThat(EnumSet.allOf(NodeState.class).stream().filter(SUCCEEDED::canTransitionTo))
                .containsExactly(STALE);
    }

    @Test
    void staleNodeReRunsThroughReady() {
        assertThat(STALE.canTransitionTo(READY)).isTrue();
        assertThat(STALE.canTransitionTo(RUNNING)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = NodeState.class, names = {"SKIPPED", "CANCELLED"})
    void endStatesAreFinal(NodeState state) {
        for (NodeState next : NodeState.values()) {
            assertThat(state.canTransitionTo(next)).as("%s -> %s", state, next).isFalse();
        }
    }

    @Test
    void everyActiveStateCanBeCancelledForSafeStop() {
        Set<NodeState> active = EnumSet.of(PENDING, READY, RUNNING, AWAITING_APPROVAL, FAILED, RETRYING, ROLLED_BACK, STALE);
        for (NodeState state : active) {
            assertThat(state.canTransitionTo(CANCELLED)).as("%s -> CANCELLED", state).isTrue();
        }
    }

    @Test
    void failedIsNotTerminalBecauseTheEngineStillHasToDecide() {
        assertThat(FAILED.isTerminal()).isFalse();
        assertThat(RETRYING.isTerminal()).isFalse();
        assertThat(SUCCEEDED.isTerminal()).isTrue();
        assertThat(ROLLED_BACK.isTerminal()).isTrue();
    }

    @Test
    void onlySucceededAndSkippedSatisfyDependents() {
        assertThat(EnumSet.allOf(NodeState.class).stream().filter(NodeState::satisfiesDependents))
                .containsExactlyInAnyOrder(SUCCEEDED, SKIPPED);
    }
}
