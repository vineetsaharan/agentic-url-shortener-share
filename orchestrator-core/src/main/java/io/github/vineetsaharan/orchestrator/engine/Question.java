package io.github.vineetsaharan.orchestrator.engine;

import java.util.List;

/**
 * A question put to a person. With options, the answer must be one of them; without, it is free text.
 *
 * @param id      stable key of the answer
 * @param context why it matters, shown beside the question
 */
public record Question(String id, String text, String context, List<String> options) {

    public Question {
        if (id == null || id.isBlank() || text == null || text.isBlank()) {
            throw new IllegalArgumentException("A question needs an id and text");
        }
        context = context == null ? "" : context;
        options = options == null ? List.of() : List.copyOf(options);
    }

    public static Question choice(String id, String text, String context, String... options) {
        return new Question(id, text, context, List.of(options));
    }

    public static Question freeText(String id, String text, String context) {
        return new Question(id, text, context, List.of());
    }
}
