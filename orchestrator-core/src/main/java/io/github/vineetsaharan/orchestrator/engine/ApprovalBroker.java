package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Meeting point between the engine and human reviewers. The engine files a request and waits; the CLI,
 * REST API or dashboard lists pending requests and records the decision. Only a person can approve:
 * nothing in the engine calls {@link #approve} or {@link #reject}.
 */
public final class ApprovalBroker {

    private record Key(String runId, NodeId nodeId) { }

    private record Pending(ApprovalRequest request, CompletableFuture<ApprovalDecision> future) { }

    private final Clock clock;
    private final Map<Key, Pending> pending = new LinkedHashMap<>();

    public ApprovalBroker(Clock clock) {
        this.clock = clock;
    }

    /** Called by the engine. Completes when a reviewer decides, or is cancelled by a safe-stop. */
    public synchronized CompletableFuture<ApprovalDecision> request(ApprovalRequest request) {
        Key key = new Key(request.runId(), request.nodeId());
        if (pending.containsKey(key)) {
            throw new IllegalStateException("Approval already pending for " + request.nodeId());
        }
        CompletableFuture<ApprovalDecision> future = new CompletableFuture<>();
        pending.put(key, new Pending(request, future));
        return future;
    }

    public synchronized List<ApprovalRequest> pending() {
        List<ApprovalRequest> requests = new ArrayList<>();
        pending.values().forEach(p -> requests.add(p.request()));
        return requests;
    }

    public synchronized List<ApprovalRequest> pending(String runId) {
        return pending().stream().filter(r -> r.runId().equals(runId)).toList();
    }

    public void approve(String runId, NodeId nodeId, String approver, String comment) {
        decide(runId, nodeId, true, approver, comment);
    }

    public void reject(String runId, NodeId nodeId, String approver, String comment) {
        decide(runId, nodeId, false, approver, comment);
    }

    /** Drops a request nobody will answer (timeout) so it no longer shows as pending. */
    synchronized void withdraw(String runId, NodeId nodeId) {
        Pending removed = pending.remove(new Key(runId, nodeId));
        if (removed != null) {
            removed.future().cancel(false);
        }
    }

    /** Safe-stop: releases every waiting node of the run. */
    synchronized void cancelRun(String runId) {
        pending.entrySet().removeIf(entry -> {
            if (entry.getKey().runId().equals(runId)) {
                entry.getValue().future().cancel(false);
                return true;
            }
            return false;
        });
    }

    private synchronized void decide(String runId, NodeId nodeId, boolean approved, String approver, String comment) {
        if (approver == null || approver.isBlank()) {
            throw new IllegalArgumentException("A decision needs a named approver");
        }
        Pending removed = pending.remove(new Key(runId, nodeId));
        if (removed == null) {
            throw new IllegalStateException("No approval pending for node " + nodeId + " in run " + runId);
        }
        removed.future().complete(new ApprovalDecision(approved, approver, comment == null ? "" : comment, clock.instant()));
    }
}
