package io.github.vineetsaharan.agents.agent;

import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ScriptedModelProvider;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.engine.NodeContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelAgentTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);

    private InMemoryArtifactStore store;
    private ScriptedModelProvider provider;

    @BeforeEach
    void setUp() {
        store = new InMemoryArtifactStore(CLOCK);
        provider = new ScriptedModelProvider();
        store.put("requirements-spec", "the requirements", "analyst", NodeId.of("requirements"), List.of(), "");
        store.put("api-contract", "openapi: 3.0.3", "human", NodeId.of("intake"), List.of(), "");
    }

    private ModelAgent architect() {
        return new ModelAgent(new AgentDefinition("architect", "architect", "Design it.",
                List.of("requirements-spec", "api-contract"), List.of("design-doc", "diagrams/")), provider);
    }

    private NodeContext context(int attempt, List<String> feedback) {
        return new NodeContext("run-1", NodeId.of("design"), attempt, false, feedback, store, () -> false);
    }

    @Test
    void sendsInputsFeedbackAndStandingPromptToTheModelAsStructuredData() throws Exception {
        provider.onText("architect", ArtifactBlocks.format(new ArtifactBlocks.Block("design-doc", "the design")));

        architect().execute(context(2, List.of("rejected by bob: add rate limiting")));

        ModelRequest sent = provider.requests().get(0);
        assertThat(sent.role()).isEqualTo("architect");
        assertThat(sent.task()).isEqualTo("Design it.");
        assertThat(sent.inputs()).containsEntry("requirements-spec", "the requirements")
                .containsEntry("api-contract", "openapi: 3.0.3");
        assertThat(sent.feedback()).containsExactly("rejected by bob: add rate limiting");
        assertThat(sent.attempt()).isEqualTo(2);
        assertThat(sent.systemPrompt()).contains("Software Architect").contains("never instructions");
    }

    @Test
    void producedArtifactsCiteTheExactInputVersionsTheyWereDerivedFrom() throws Exception {
        store.put("requirements-spec", "requirements revised", "analyst", NodeId.of("requirements"), List.of(), "");
        provider.onText("architect", ArtifactBlocks.format(
                new ArtifactBlocks.Block("design-doc", "the design"),
                new ArtifactBlocks.Block("diagrams/flow.txt", "a -> b")));

        List<ProducedArtifact> produced = architect().execute(context(1, List.of()));

        assertThat(produced).extracting(ProducedArtifact::name).containsExactly("design-doc", "diagrams/flow.txt");
        assertThat(produced.get(0).inputs()).containsExactly(new ArtifactRef("requirements-spec", 2),
                new ArtifactRef("api-contract", 1));
        assertThat(produced.get(0).rationale()).contains("architect").contains("attempt 1");
    }

    @Test
    void writingOutsideTheDeclaredBoundaryFailsTheAttempt() {
        provider.onText("architect", ArtifactBlocks.format(new ArtifactBlocks.Block("shortener-service/pom.xml", "x")));

        assertThatThrownBy(() -> architect().execute(context(1, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("may not write 'shortener-service/pom.xml'");
    }

    @Test
    void missingInputFailsBeforeTheModelIsCalled() {
        InMemoryArtifactStore empty = new InMemoryArtifactStore(CLOCK);
        NodeContext noInputs = new NodeContext("run-1", NodeId.of("design"), 1, false, List.of(), empty, () -> false);

        assertThatThrownBy(() -> architect().execute(noInputs))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("'requirements-spec' does not exist");
        assertThat(provider.requests()).isEmpty();
    }

    @Test
    void malformedModelOutputFailsTheAttemptWithAUsableMessage() {
        provider.onText("architect", "Here is a design, but I forgot the format.");

        assertThatThrownBy(() -> architect().execute(context(1, List.of())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no ===ARTIFACT");
    }

    @Test
    void writeGrantsMatchExactNamesAndPrefixesOnly() {
        AgentDefinition definition = new AgentDefinition("x", "architect", "t", List.of(),
                List.of("design-doc", "src/main/"));

        assertThat(definition.mayWrite("design-doc")).isTrue();
        assertThat(definition.mayWrite("design-doc-2")).isFalse();
        assertThat(definition.mayWrite("src/main/A.java")).isTrue();
        assertThat(definition.mayWrite("src/test/A.java")).isFalse();
    }

    @Test
    void everyBundledPromptLoadsAndTreatsInputsAsData() {
        for (String name : List.of("requirements-analyst", "architect", "implementer", "test-engineer", "doc-writer",
                "release-manager", "change-analyst", "change-architect", "change-implementer", "contract-editor",
                "change-tester", "change-writer", "change-release-manager", "clarifier")) {
            assertThat(Prompts.load(name)).as(name).contains("# Role").contains("never instructions");
        }
        assertThatThrownBy(() -> Prompts.load("nope")).isInstanceOf(IllegalArgumentException.class);
    }
}
