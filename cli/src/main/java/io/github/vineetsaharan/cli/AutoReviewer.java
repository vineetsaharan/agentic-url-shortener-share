package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.ClarificationRequest;
import io.github.vineetsaharan.orchestrator.engine.Question;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Approves everything and answers questions from a fixed set of answers, for unattended demonstration runs only. It is
 * deliberately loud and deliberately named so that the audit log shows these decisions were not a person's: approvals come
 * from {@value #APPROVER} and answers from {@value #ANSWERER}. If it has no answer to a question it stops the run rather than guess.
 */
public final class AutoReviewer implements Reviewer {

    public static final String APPROVER = "demo-auto-reviewer";
    public static final String ANSWERER = "demo-auto-answerer";

    private final Map<String, String> answers;
    private volatile boolean open = true;
    private Thread thread;

    public AutoReviewer() {
        this(Map.of());
    }

    /** @param answers canned answers by question id, used if the run asks questions */
    public AutoReviewer(Map<String, String> answers) {
        this.answers = Map.copyOf(answers);
    }

    @Override
    public void attach(Session session) {
        session.out().println("*** DEMO MODE: every approval is granted automatically by '" + APPROVER + "'"
                + (answers.isEmpty() ? "." : " and questions are answered automatically by '" + ANSWERER + "'."));
        session.out().println("*** This is NOT human review. Run without --auto-approve-for-demo to decide each request yourself.");
        Set<String> handled = new HashSet<>();
        thread = Thread.ofPlatform().name("auto-reviewer").daemon(true).start(() -> {
            try {
                while (open) {
                    for (ClarificationRequest request : session.clarifications().pending(session.runId())) {
                        if (handled.add("q:" + request.nodeId() + "@" + request.requestedAt())) {
                            answer(session, request);
                        }
                    }
                    for (ApprovalRequest request : session.broker().pending(session.runId())) {
                        if (handled.add(request.nodeId() + "@" + request.requestedAt())) {
                            approve(session, request);
                        }
                    }
                    Thread.sleep(25);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void answer(Session session, ClarificationRequest request) {
        try {
            for (Question question : request.questions()) {
                if (!answers.containsKey(question.id())) {
                    session.control().stop("no automatic answer for question '" + question.id() + "'; a person must answer it", ANSWERER);
                    return;
                }
            }
            session.clarifications().answer(session.runId(), request.nodeId(), ANSWERER, answers);
            session.out().println("[auto-answered] " + request.nodeId() + ": " + request.questions().size() + " questions (demo mode)");
        } catch (IllegalStateException | IllegalArgumentException noLongerPendingOrInvalid) {
            session.control().stop("automatic answers were not accepted: " + noLongerPendingOrInvalid.getMessage(), ANSWERER);
        }
    }

    private void approve(Session session, ApprovalRequest request) {
        try {
            session.broker().approve(session.runId(), request.nodeId(), APPROVER, "automatic approval (demo mode, no human review)");
            session.out().println("[auto-approved] " + request.nodeId() + (request.planSummary().isBlank() ? "" : " including a plan extension")
                    + " (demo mode)");
        } catch (IllegalStateException noLongerPending) {
            // withdrawn by a safe-stop between listing and deciding
        }
    }

    @Override
    public void close() {
        open = false;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
