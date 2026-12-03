package io.github.vineetsaharan.orchestrator.audit;

import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;

/**
 * One entry of the audit log. {@code hash} covers every other field plus {@code prevHash}, so changing,
 * removing or reordering any earlier entry breaks the chain from that point on.
 *
 * @param seq      0-based position in the log; must be gap-free
 * @param runId    the workflow run this entry belongs to
 * @param type     what happened, e.g. NODE_TRANSITION, APPROVAL_GRANTED, POLICY_VIOLATION
 * @param nodeId   the node concerned, or null for run-level events
 * @param actor    who did it: an agent name, the orchestrator, or a human user id
 * @param data     free-form details; sorted by key so the hash is stable
 */
public record AuditRecord(long seq, Instant timestamp, String runId, String type, String nodeId,
                          String actor, Map<String, String> data, String prevHash, String hash) {

    public AuditRecord {
        data = Map.copyOf(new TreeMap<>(data));
    }
}
