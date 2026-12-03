package io.github.vineetsaharan.agents.agent;

import io.github.vineetsaharan.agents.artifact.ArtifactBlocks;
import io.github.vineetsaharan.agents.model.ModelProvider;
import io.github.vineetsaharan.agents.model.ModelRequest;
import io.github.vineetsaharan.agents.model.ModelResponse;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.engine.NodeAction;
import io.github.vineetsaharan.orchestrator.engine.NodeContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An SDLC agent: reads its declared inputs from the artifact store, asks the model, and turns the answer into
 * proposed artifacts whose lineage points at the exact input versions it used.
 *
 * <p>The agent proposes; it never stores. Storing happens only after the engine's gates and any approval, which
 * keeps control of what enters the shared record outside the model.
 */
public final class ModelAgent implements NodeAction {

    private final AgentDefinition definition;
    private final ModelProvider provider;
    private final String systemPrompt;

    public ModelAgent(AgentDefinition definition, ModelProvider provider) {
        this.definition = definition;
        this.provider = provider;
        this.systemPrompt = Prompts.load(definition.promptResource());
    }

    @Override
    public List<ProducedArtifact> execute(NodeContext context) throws Exception {
        Map<String, String> inputs = new LinkedHashMap<>();
        List<ArtifactRef> lineage = new ArrayList<>();
        for (String name : definition.inputArtifacts()) {
            ArtifactVersion version = context.artifacts().latest(name)
                    .orElseThrow(() -> new IllegalStateException("Required input artifact '" + name + "' does not exist"));
            inputs.put(name, version.content());
            lineage.add(version.ref());
        }

        ModelResponse response = provider.complete(new ModelRequest(definition.role(), systemPrompt,
                definition.task(), inputs, context.feedback(), context.attempt(), context.isFallback()));

        List<ArtifactBlocks.Block> blocks = ArtifactBlocks.parse(response.content());
        List<ProducedArtifact> produced = new ArrayList<>();
        for (ArtifactBlocks.Block block : blocks) {
            if (!definition.mayWrite(block.name())) {
                throw new IllegalArgumentException("Agent '" + definition.role() + "' may not write '" + block.name()
                        + "'; allowed: " + definition.writes());
            }
            produced.add(new ProducedArtifact(block.name(), block.content(), lineage,
                    definition.role() + " attempt " + context.attempt()));
        }
        return produced;
    }
}
