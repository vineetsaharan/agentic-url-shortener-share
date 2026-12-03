package io.github.vineetsaharan.orchestrator.engine;

import java.util.List;
import java.util.Map;

/**
 * How a running node asks a person something. The call blocks until a human answers, the request times out, or the run
 * is safe-stopped; an unanswered question is never answered on the human's behalf.
 */
@FunctionalInterface
public interface HumanInput {

    /** Returns the answer for each question id. */
    Map<String, String> ask(List<Question> questions) throws Exception;

    /** Used where no one can be asked (for example in unit tests of an agent). */
    static HumanInput unavailable() {
        return questions -> {
            throw new IllegalStateException("No human input channel is attached to this run");
        };
    }
}
