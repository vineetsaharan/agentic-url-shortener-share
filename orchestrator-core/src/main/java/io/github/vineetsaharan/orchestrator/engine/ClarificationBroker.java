package io.github.vineetsaharan.orchestrator.engine;

import io.github.vineetsaharan.orchestrator.graph.NodeId;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Meeting point between a node that needs a person's input and the person. Like approvals, nothing in the engine
 * answers a question: only a call to {@link #answer} from the CLI, API or dashboard does, under a named person.
 */
public final class ClarificationBroker {

    private static final int MAX_FREE_TEXT = 500;

    private record Key(String runId, NodeId nodeId) { }

    private record Pending(ClarificationRequest request, CompletableFuture<ClarificationAnswers> future) { }

    private final Clock clock;
    private final Map<Key, Pending> pending = new LinkedHashMap<>();

    public ClarificationBroker(Clock clock) {
        this.clock = clock;
    }

    synchronized CompletableFuture<ClarificationAnswers> request(ClarificationRequest request) {
        Key key = new Key(request.runId(), request.nodeId());
        if (pending.containsKey(key)) {
            throw new IllegalStateException("Questions already pending for " + request.nodeId());
        }
        CompletableFuture<ClarificationAnswers> future = new CompletableFuture<>();
        pending.put(key, new Pending(request, future));
        return future;
    }

    public synchronized List<ClarificationRequest> pending(String runId) {
        List<ClarificationRequest> result = new ArrayList<>();
        pending.values().forEach(p -> {
            if (p.request().runId().equals(runId)) {
                result.add(p.request());
            }
        });
        return result;
    }

    /**
     * Records a person's answers. Every question must be answered; an optioned question accepts only one of its
     * options. Invalid answers throw {@link IllegalArgumentException} and leave the request pending so the person can retry.
     */
    public synchronized void answer(String runId, NodeId nodeId, String answeredBy, Map<String, String> values) {
        if (answeredBy == null || answeredBy.isBlank()) {
            throw new IllegalArgumentException("Answers need a named person");
        }
        Pending found = pending.get(new Key(runId, nodeId));
        if (found == null) {
            throw new IllegalStateException("No questions pending for node " + nodeId + " in run " + runId);
        }
        Map<String, String> cleaned = new LinkedHashMap<>();
        for (Question question : found.request().questions()) {
            String value = values.get(question.id());
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Question '" + question.id() + "' needs an answer");
            }
            value = value.strip();
            if (!question.options().isEmpty() && !question.options().contains(value)) {
                throw new IllegalArgumentException("Answer to '" + question.id() + "' must be one of " + question.options());
            }
            if (question.options().isEmpty() && value.length() > MAX_FREE_TEXT) {
                throw new IllegalArgumentException("Answer to '" + question.id() + "' is longer than " + MAX_FREE_TEXT + " characters");
            }
            cleaned.put(question.id(), value);
        }
        pending.remove(new Key(runId, nodeId));
        found.future().complete(new ClarificationAnswers(answeredBy, cleaned, clock.instant()));
    }

    synchronized void withdraw(String runId, NodeId nodeId) {
        Pending removed = pending.remove(new Key(runId, nodeId));
        if (removed != null) {
            removed.future().cancel(false);
        }
    }

    synchronized void cancelRun(String runId) {
        pending.entrySet().removeIf(entry -> {
            if (entry.getKey().runId().equals(runId)) {
                entry.getValue().future().cancel(false);
                return true;
            }
            return false;
        });
    }
}
