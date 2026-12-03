package io.github.vineetsaharan.agents.model;

/**
 * The only place the system talks to a model. Agents depend on this interface, never on a vendor SDK, so the
 * deterministic {@link ScriptedModelProvider} and a real LLM provider are interchangeable.
 */
public interface ModelProvider {

    /** Throwing means the attempt failed; the engine decides whether to retry. */
    ModelResponse complete(ModelRequest request) throws Exception;
}
