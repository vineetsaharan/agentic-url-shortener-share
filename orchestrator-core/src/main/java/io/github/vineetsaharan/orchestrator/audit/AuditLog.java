package io.github.vineetsaharan.orchestrator.audit;

import java.util.List;
import java.util.Map;

/** Append-only, tamper-evident record of everything the orchestrator and its agents did. */
public interface AuditLog {

    /** Adds an entry linked to the previous one and returns it. Implementations must be thread-safe. */
    AuditRecord append(String runId, String type, String nodeId, String actor, Map<String, String> data);

    /** All entries in order. */
    List<AuditRecord> records();

    /** Re-reads the stored log and checks the whole chain, not just what is cached in memory. */
    ChainVerification verify();

    /**
     * Hash of the latest entry. Storing this somewhere the log's writer cannot reach (a ticket, a signed
     * report) is what makes deletion of the log's tail detectable; the chain alone cannot show it.
     */
    String headHash();
}
