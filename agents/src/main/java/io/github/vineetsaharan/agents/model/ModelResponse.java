package io.github.vineetsaharan.agents.model;

public record ModelResponse(String content, int inputTokens, int outputTokens) {

    /** A response with a rough token estimate (about four characters per token). */
    public static ModelResponse of(String content) {
        return new ModelResponse(content, 0, Math.max(1, content.length() / 4));
    }
}
