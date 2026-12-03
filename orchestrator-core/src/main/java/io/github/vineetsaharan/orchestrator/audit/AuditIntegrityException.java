package io.github.vineetsaharan.orchestrator.audit;

/** Thrown when an existing audit log fails verification; the engine must refuse to continue appending to it. */
public class AuditIntegrityException extends RuntimeException {

    public AuditIntegrityException(String message) {
        super(message);
    }
}
