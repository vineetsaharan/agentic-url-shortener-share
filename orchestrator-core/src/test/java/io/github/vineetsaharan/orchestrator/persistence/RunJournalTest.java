package io.github.vineetsaharan.orchestrator.persistence;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import io.github.vineetsaharan.orchestrator.util.Hashing;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunJournalTest {

    private static final Clock CLOCK = Clock.systemUTC();
    private static final Instant T0 = Instant.parse("2026-10-24T12:00:00Z");

    private final InMemoryRunJournal journal = new InMemoryRunJournal();

    private static RunRecord run(String id, Instant at) {
        return RunRecord.started(id, "greenfield", "", "alice", at, "runs/" + id);
    }

    private static ArtifactVersion version(String name, int number, String content, List<ArtifactRef> inputs) {
        return new ArtifactVersion(name, number, content, Hashing.sha256Hex(content), "agent", NodeId.of("n"), inputs, "",
                T0);
    }

    @Test
    void aRunIdCanOnlyBeUsedOnce() {
        journal.register(run("r1", T0));

        assertThatThrownBy(() -> journal.register(run("r1", T0))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theLatestStateOfANodeWinsAndCarriesItsDefinition() {
        journal.register(run("r1", T0));
        journal.nodeState("r1", new StoredNode(NodeId.of("design"), "Design it", List.of(NodeId.of("req")), true,
                NodeState.RUNNING, "started", T0));
        journal.nodeState("r1", new StoredNode(NodeId.of("design"), "Design it", List.of(NodeId.of("req")), true,
                NodeState.SUCCEEDED, "done", T0.plusSeconds(5)));

        RunSnapshot snapshot = journal.load("r1");

        assertThat(snapshot.nodes()).hasSize(1);
        assertThat(snapshot.states()).containsEntry(NodeId.of("design"), NodeState.SUCCEEDED);
        assertThat(snapshot.nodes().get(0).dependsOn()).containsExactly(NodeId.of("req"));
        assertThat(snapshot.nodes().get(0).highImpact()).isTrue();
    }

    @Test
    void storingTheSameArtifactVersionTwiceKeepsOne() {
        journal.register(run("r1", T0));
        ArtifactVersion v1 = version("spec", 1, "text", List.of());

        journal.artifact("r1", v1);
        journal.artifact("r1", v1);

        assertThat(journal.load("r1").artifacts()).containsExactly(v1);
    }

    @Test
    void onlyRunsThatLookAliveAreMarkedInterruptedAtStartup() {
        journal.register(run("alive", T0));
        journal.register(run("done", T0.plusSeconds(1)));
        journal.finish("done", StoredRunStatus.SUCCEEDED, "", T0.plusSeconds(9));

        List<RunRecord> marked = journal.markAllRunningInterrupted("process restarted");

        assertThat(marked).extracting(RunRecord::runId).containsExactly("alive");
        assertThat(journal.find("alive").orElseThrow().status()).isEqualTo(StoredRunStatus.INTERRUPTED);
        assertThat(journal.find("alive").orElseThrow().reason()).isEqualTo("process restarted");
        assertThat(journal.find("done").orElseThrow().status()).isEqualTo(StoredRunStatus.SUCCEEDED);
    }

    @Test
    void onlyInterruptedOrStoppedRunsCanBeResumedAndEachResumeIsCounted() {
        journal.register(run("r1", T0));
        assertThatThrownBy(() -> journal.markResumed("r1")).as("a live run").isInstanceOf(IllegalStateException.class);

        journal.markAllRunningInterrupted("restart");
        RunRecord resumed = journal.markResumed("r1");

        assertThat(resumed.status()).isEqualTo(StoredRunStatus.RUNNING);
        assertThat(resumed.resumeCount()).isEqualTo(1);

        journal.finish("r1", StoredRunStatus.FAILED, "node failed", T0.plusSeconds(3));
        assertThatThrownBy(() -> journal.markResumed("r1")).as("a failed run").isInstanceOf(IllegalStateException.class);
    }

    @Test
    void runsAreListedNewestFirst() {
        journal.register(run("old", T0));
        journal.register(run("new", T0.plusSeconds(60)));

        assertThat(journal.runs()).extracting(RunRecord::runId).containsExactly("new", "old");
    }

    // ------------------------------------------------------------ restoring artifacts

    @Test
    void restoredArtifactsKeepTheirVersionsAndLineage() {
        ArtifactVersion spec1 = version("spec", 1, "one", List.of());
        ArtifactVersion spec2 = version("spec", 2, "two", List.of());
        ArtifactVersion design = version("design", 1, "d", List.of(spec2.ref()));
        InMemoryArtifactStore store = new InMemoryArtifactStore(CLOCK);

        store.restore(List.of(spec1, spec2, design));

        assertThat(store.latest("spec").orElseThrow()).isEqualTo(spec2);
        assertThat(store.lineage(design.ref())).containsExactly(spec2);
        assertThat(store.history("spec")).containsExactly(spec1, spec2);
    }

    @Test
    void anArtifactWhoseContentDoesNotMatchItsHashIsRefused() {
        ArtifactVersion good = version("spec", 1, "original", List.of());
        ArtifactVersion tampered = new ArtifactVersion("spec", 1, "edited in the database", good.contentHash(), "agent",
                NodeId.of("n"), List.of(), "", T0);

        assertThatThrownBy(() -> new InMemoryArtifactStore(CLOCK).restore(List.of(tampered)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("hash");
    }

    @Test
    void gapsInVersionsAndMissingInputsAreRefused() {
        ArtifactVersion skipped = version("spec", 2, "two", List.of());
        ArtifactVersion orphan = version("design", 1, "d", List.of(new ArtifactRef("spec", 7)));

        assertThatThrownBy(() -> new InMemoryArtifactStore(CLOCK).restore(List.of(skipped)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("consecutive");
        assertThatThrownBy(() -> new InMemoryArtifactStore(CLOCK).restore(
                List.of(version("spec", 1, "one", List.of()), orphan)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("missing input");
    }

    @Test
    void onlyAnEmptyStoreCanBeRestored() {
        InMemoryArtifactStore store = new InMemoryArtifactStore(CLOCK);
        store.put("spec", "x", "agent", NodeId.of("n"), List.of(), "");

        assertThatThrownBy(() -> store.restore(List.of(version("other", 1, "y", List.of()))))
                .isInstanceOf(IllegalStateException.class);
    }
}
