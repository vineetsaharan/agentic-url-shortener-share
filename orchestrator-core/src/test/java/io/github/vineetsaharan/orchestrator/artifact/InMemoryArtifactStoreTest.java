package io.github.vineetsaharan.orchestrator.artifact;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.util.Hashing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryArtifactStoreTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);

    private InMemoryArtifactStore store;

    @BeforeEach
    void setUp() {
        store = new InMemoryArtifactStore(CLOCK);
    }

    private PutResult put(String name, String content, ArtifactRef... inputs) {
        return store.put(name, content, "agent", NodeId.of("node-" + name), List.of(inputs), "test");
    }

    @Test
    void sha256MatchesKnownVector() {
        assertThat(Hashing.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void firstVersionIsOneAndCarriesProvenance() {
        PutResult result = store.put("spec", "v1 text", "requirements-agent", NodeId.of("requirements"),
                List.of(), "initial");

        ArtifactVersion version = result.artifact();
        assertThat(result.changed()).isTrue();
        assertThat(version.ref()).isEqualTo(new ArtifactRef("spec", 1));
        assertThat(version.contentHash()).isEqualTo(Hashing.sha256Hex("v1 text"));
        assertThat(version.producedBy()).isEqualTo("requirements-agent");
        assertThat(version.producerNode()).isEqualTo(NodeId.of("requirements"));
        assertThat(version.rationale()).isEqualTo("initial");
        assertThat(version.createdAt()).isEqualTo(Instant.parse("2026-10-24T12:00:00Z"));
    }

    @Test
    void changedContentCreatesTheNextVersionAndKeepsTheOldOne() {
        put("spec", "one");
        PutResult second = put("spec", "two");

        assertThat(second.changed()).isTrue();
        assertThat(second.artifact().version()).isEqualTo(2);
        assertThat(store.latest("spec").orElseThrow().content()).isEqualTo("two");
        assertThat(store.get(new ArtifactRef("spec", 1)).content()).isEqualTo("one");
        assertThat(store.history("spec")).extracting(ArtifactVersion::version).containsExactly(1, 2);
    }

    @Test
    void identicalContentAndInputsStoresNothingNew() {
        PutResult first = put("spec", "same");
        PutResult again = put("spec", "same");

        assertThat(again.changed()).isFalse();
        assertThat(again.artifact()).isEqualTo(first.artifact());
        assertThat(store.history("spec")).hasSize(1);
    }

    @Test
    void sameContentFromNewerInputsIsRecordedAsANewVersion() {
        put("spec", "one");
        put("code", "same code", new ArtifactRef("spec", 1));
        put("spec", "two");

        PutResult rederived = put("code", "same code", new ArtifactRef("spec", 2));

        assertThat(rederived.changed()).isTrue();
        assertThat(rederived.artifact().version()).isEqualTo(2);
    }

    @Test
    void unknownInputIsRejectedAndNothingIsStored() {
        assertThatThrownBy(() -> put("code", "x", new ArtifactRef("spec", 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("spec@1");
        assertThat(store.latest("code")).isEmpty();
    }

    @Test
    void unknownLookupsFailClearly() {
        assertThat(store.latest("nope")).isEmpty();
        assertThat(store.history("nope")).isEmpty();
        assertThatThrownBy(() -> store.get(new ArtifactRef("nope", 1))).isInstanceOf(IllegalArgumentException.class);
        put("spec", "x");
        assertThatThrownBy(() -> store.get(new ArtifactRef("spec", 2))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThatThrownBy(() -> put(" ", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.put("a", null, "agent", NodeId.of("n"), List.of(), "r"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ArtifactRef("a", 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lineageTracesBackThroughEveryStageNearestFirst() {
        put("requirements", "req");
        put("design", "design", new ArtifactRef("requirements", 1));
        put("api-code", "api", new ArtifactRef("design", 1));
        put("analytics-code", "analytics", new ArtifactRef("design", 1));
        put("test-report", "report", new ArtifactRef("api-code", 1), new ArtifactRef("analytics-code", 1));

        List<ArtifactVersion> lineage = store.lineage(new ArtifactRef("test-report", 1));

        assertThat(lineage).extracting(ArtifactVersion::name)
                .containsExactly("api-code", "analytics-code", "design", "requirements");
    }

    @Test
    void lineageOfARootIsEmpty() {
        put("requirements", "req");

        assertThat(store.lineage(new ArtifactRef("requirements", 1))).isEmpty();
    }

    @Test
    void dependentsShowTheBlastRadiusOfAChange() {
        put("requirements", "req");
        put("design", "design", new ArtifactRef("requirements", 1));
        put("api-code", "api", new ArtifactRef("design", 1));
        put("unrelated", "other");

        List<ArtifactVersion> dependents = store.dependentsOf(new ArtifactRef("requirements", 1));

        assertThat(dependents).extracting(ArtifactVersion::name).containsExactly("design", "api-code");
        assertThat(store.dependentsOf(new ArtifactRef("api-code", 1))).isEmpty();
    }

    @Test
    void inputsAreOutdatedOnlyWhenTheUpstreamContentActuallyChanged() {
        put("design", "design v1");
        put("api-code", "api", new ArtifactRef("design", 1));
        assertThat(store.outdatedInputs(new ArtifactRef("api-code", 1))).isEmpty();

        put("design", "design v2");

        assertThat(store.outdatedInputs(new ArtifactRef("api-code", 1)))
                .containsExactly(new ArtifactRef("design", 1));
    }

    @Test
    void upstreamRevertToIdenticalContentDoesNotMakeDownstreamOutdated() {
        put("design", "design v1");
        put("api-code", "api", new ArtifactRef("design", 1));
        put("design", "design v2");
        put("design", "design v1");

        assertThat(store.latest("design").orElseThrow().version()).isEqualTo(3);
        assertThat(store.outdatedInputs(new ArtifactRef("api-code", 1))).isEmpty();
    }
}
