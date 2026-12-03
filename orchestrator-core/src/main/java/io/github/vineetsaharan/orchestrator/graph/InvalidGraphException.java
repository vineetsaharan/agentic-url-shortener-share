package io.github.vineetsaharan.orchestrator.graph;

/** Thrown when a workflow definition is malformed: duplicate ids, unknown dependencies, or a cycle. */
public class InvalidGraphException extends RuntimeException {

    public InvalidGraphException(String message) {
        super(message);
    }
}
