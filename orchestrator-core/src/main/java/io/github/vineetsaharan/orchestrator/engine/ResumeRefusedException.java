package io.github.vineetsaharan.orchestrator.engine;

/**
 * A run cannot be resumed safely. The message says why in terms a person can act on; the run is left exactly as it was.
 * Refusing is the designed outcome whenever resuming would mean guessing.
 */
public final class ResumeRefusedException extends RuntimeException {

    public ResumeRefusedException(String message) {
        super(message);
    }
}
