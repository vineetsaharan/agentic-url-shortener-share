package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.orchestrator.engine.Question;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The text format a clarifying agent uses to ask questions: blocks of {@code id:}, {@code text:}, {@code context:} and
 * {@code options:} lines (options separated by "|", empty for a free-text answer), blocks separated by a line
 * {@code ---}. Malformed output is an error so the attempt fails visibly instead of asking a person something garbled.
 */
public final class QuestionFormat {

    private QuestionFormat() {
    }

    public static List<Question> parse(String text) {
        List<Question> questions = new ArrayList<>();
        Map<String, String> current = new HashMap<>();
        for (String raw : (text + "\n---").split("\\R")) {
            String line = raw.strip();
            if (line.equals("---")) {
                if (!current.isEmpty()) {
                    questions.add(build(current));
                    current = new HashMap<>();
                }
                continue;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                current.put(line.substring(0, colon).strip().toLowerCase(Locale.ROOT), line.substring(colon + 1).strip());
            }
        }
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("No questions found");
        }
        return questions;
    }

    private static Question build(Map<String, String> fields) {
        String id = fields.get("id");
        String text = fields.get("text");
        if (id == null || text == null) {
            throw new IllegalArgumentException("A question needs an 'id:' and a 'text:' line, got " + fields.keySet());
        }
        String optionsLine = fields.getOrDefault("options", "");
        List<String> options = optionsLine.isBlank() ? List.of()
                : Arrays.stream(optionsLine.split("\\|")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        return new Question(id, text, fields.getOrDefault("context", ""), options);
    }
}
