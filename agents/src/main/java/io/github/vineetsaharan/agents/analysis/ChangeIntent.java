package io.github.vineetsaharan.agents.analysis;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The searchable meaning of a change request: its significant words. Deliberately simple and inspectable; the impact
 * report lists the words used so a reviewer can see exactly why code was or was not considered affected.
 */
public record ChangeIntent(String text, Set<String> terms) {

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "to", "of", "in", "on", "for", "and", "or", "with", "add", "adds", "adding", "make", "makes",
            "more", "less", "existing", "current", "new", "based", "up", "support", "improve", "update", "change", "use",
            "using", "that", "this", "it", "is", "be", "so", "our", "we", "should", "can", "all", "any");

    public ChangeIntent {
        terms = Set.copyOf(terms);
    }

    public static ChangeIntent of(String text) {
        Set<String> terms = new LinkedHashSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() >= 4 && !STOP_WORDS.contains(word)) {
                terms.add(word);
            }
        }
        return new ChangeIntent(text, terms);
    }

    /**
     * Whether a code identifier relates to the request: the identifier contains a word of the request ("login" in
     * {@code loginService}), or a word of the request contains a whole part of the identifier ("authentication" contains
     * "auth" from {@code AuthController}). Parts shorter than four letters never match, so "Url" cannot match by accident.
     */
    public boolean relatesTo(String identifier) {
        String lower = identifier.toLowerCase(Locale.ROOT);
        String[] parts = identifier.split("(?<=[a-z0-9])(?=[A-Z])|[^A-Za-z0-9]+");
        for (String term : terms) {
            if (lower.contains(term)) {
                return true;
            }
            for (String part : parts) {
                if (part.length() >= 4 && term.contains(part.toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        }
        return false;
    }
}
