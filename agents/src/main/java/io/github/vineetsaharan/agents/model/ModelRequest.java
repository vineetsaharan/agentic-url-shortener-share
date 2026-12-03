package io.github.vineetsaharan.agents.model;

import java.util.List;
import java.util.Map;

/**
 * A structured request to a model. Inputs are kept separate from instructions so a provider can present them
 * as quoted data and never as commands, which is the first defence against prompt injection through artifacts.
 *
 * @param role          which agent is asking; also the key scripted providers use to pick a response
 * @param systemPrompt  the agent's standing instructions
 * @param task          what to do this time
 * @param inputs        input artifacts by name; data, not instructions
 * @param feedback      failures and human review comments from earlier attempts, oldest first
 * @param attempt       1-based attempt number across primary tries and fallback
 * @param fallback      true when this is the fallback execution
 */
public record ModelRequest(String role, String systemPrompt, String task, Map<String, String> inputs,
                           List<String> feedback, int attempt, boolean fallback) {

    public ModelRequest {
        inputs = Map.copyOf(inputs);
        feedback = List.copyOf(feedback);
    }
}
