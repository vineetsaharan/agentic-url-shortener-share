package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.engine.ApprovalRequest;
import io.github.vineetsaharan.orchestrator.engine.ClarificationRequest;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.engine.Question;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Asks a person, at the terminal, to answer questions and to approve or reject each request. This is the human checkpoint:
 * nothing waiting for a person proceeds until the reader types an answer, and the answer is recorded under the reader's name.
 *
 * <p>Only what is typed after a prompt appears may answer it. Lines typed earlier, while a build was running for example, are
 * thrown away: otherwise they would approve something the person has not been shown. A terminal hands over whole lines only,
 * so characters typed early without Enter stay on the line and are part of whatever the person then enters.
 *
 * <p>If input ends (no terminal, closed pipe) the run is safe-stopped rather than approved or answered by default.
 */
public final class ConsoleReviewer implements Reviewer {

    private static final int VIEW_LINES = 60;

    private final BufferedReader in;
    private final String person;
    private final boolean discardTypedAhead;
    private volatile boolean open = true;
    private Thread thread;

    /** A person at a keyboard: whatever was typed before a prompt appeared is ignored. */
    public ConsoleReviewer(InputStream input, String person) {
        this(input, person, true);
    }

    private ConsoleReviewer(InputStream input, String person, boolean discardTypedAhead) {
        this.in = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        this.person = person;
        this.discardTypedAhead = discardTypedAhead;
    }

    /** A person played from a prepared script, all of which exists before the first prompt. For tests only. */
    static ConsoleReviewer scripted(InputStream input, String person) {
        return new ConsoleReviewer(input, person, false);
    }

    @Override
    public void attach(Session session) {
        Set<String> handled = new HashSet<>();
        thread = Thread.ofPlatform().name("console-reviewer").daemon(true).start(() -> {
            try {
                while (open) {
                    for (ClarificationRequest request : session.clarifications().pending(session.runId())) {
                        if (handled.add("q:" + request.nodeId() + "@" + request.requestedAt())) {
                            askQuestions(session, request);
                        }
                    }
                    for (ApprovalRequest request : session.broker().pending(session.runId())) {
                        if (handled.add(request.nodeId() + "@" + request.requestedAt())) {
                            review(session, request);
                        }
                    }
                    Thread.sleep(50);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ------------------------------------------------------------------ questions

    private void askQuestions(Session session, ClarificationRequest request) {
        PrintStream out = session.out();
        out.println();
        out.println("================ QUESTIONS FOR YOU ================");
        out.println("Step: " + request.nodeId() + "   asked by: " + request.askedBy());
        out.println("Your answers decide what gets built. Choose a number, or type the option.");
        Map<String, String> answers = new LinkedHashMap<>();
        for (Question question : request.questions()) {
            String answer = ask(out, question);
            if (answer == null) {
                session.control().stop("no terminal input available to answer " + request.nodeId(), person);
                return;
            }
            answers.put(question.id(), answer);
        }
        try {
            session.clarifications().answer(session.runId(), request.nodeId(), person, answers);
            out.println("Answers recorded for " + person + ".");
        } catch (IllegalStateException | IllegalArgumentException noLongerPendingOrInvalid) {
            out.println("(Answers were not accepted: " + noLongerPendingOrInvalid.getMessage() + ")");
        }
    }

    /** Returns the answer, or null if input ended. */
    private String ask(PrintStream out, Question question) {
        out.println();
        out.println(question.text());
        if (!question.context().isBlank()) {
            out.println("  (" + question.context() + ")");
        }
        List<String> options = question.options();
        for (int i = 0; i < options.size(); i++) {
            out.printf("  %d. %s%n", i + 1, options.get(i));
        }
        while (open) {
            discardTypedAhead(out);
            out.print("> ");
            out.flush();
            String line = readLine();
            if (line == null) {
                return null;
            }
            String text = line.strip();
            if (options.isEmpty()) {
                if (!text.isBlank()) {
                    return text;
                }
            } else {
                if (options.contains(text)) {
                    return text;
                }
                try {
                    int index = Integer.parseInt(text);
                    if (index >= 1 && index <= options.size()) {
                        return options.get(index - 1);
                    }
                } catch (NumberFormatException notANumber) {
                    // fall through to the message below
                }
            }
            out.println("Please choose one of the options" + (options.isEmpty() ? "" : " (1-" + options.size() + ")") + ".");
        }
        return null;
    }

    // ------------------------------------------------------------------ approvals

    private void review(Session session, ApprovalRequest request) {
        PrintStream out = session.out();
        out.println();
        out.println("================ APPROVAL NEEDED ================");
        out.println("Node: " + request.nodeId() + "   proposed by: " + request.requestedBy());
        for (AuditRecord record : session.audit().records()) {
            if (record.type().equals("APPROVAL_ESCALATED") && request.nodeId().value().equals(record.nodeId())) {
                out.println("Why a human is needed: " + record.data().getOrDefault("message", ""));
            }
        }
        List<ProducedArtifact> proposed = request.proposed();
        out.println("Proposed artifacts (" + proposed.size() + "):");
        for (int i = 0; i < proposed.size(); i++) {
            ProducedArtifact artifact = proposed.get(i);
            out.printf("  %2d. %s  (%d lines)%n", i + 1, artifact.name(), artifact.content().lines().count());
        }
        if (!request.planSummary().isBlank()) {
            out.println("Approving also ADDS THESE STEPS to the plan:");
            request.planSummary().lines().forEach(line -> out.println("    " + line));
        }
        while (open) {
            discardTypedAhead(out);
            out.print("[a]pprove  [r]eject  [v N] view artifact N  [s]top run > ");
            out.flush();
            String line = readLine();
            if (line == null) {
                session.control().stop("no terminal input available for approval of " + request.nodeId(), person);
                return;
            }
            String command = line.strip();
            // Lower-cased once, independent of the machine's language, and compared exactly. equalsIgnoreCase would also accept
            // characters that merely fold to a letter, such as the long s (U+017F) for "s", which is the stop command.
            String lower = command.toLowerCase(Locale.ROOT);
            try {
                if (lower.equals("a")) {
                    session.broker().approve(session.runId(), request.nodeId(), person, "approved at the console");
                    out.println("Approved by " + person + ".");
                    return;
                } else if (lower.equals("r")) {
                    discardTypedAhead(out);
                    out.print("Reason (sent back to the agent) > ");
                    out.flush();
                    String reason = readLine();
                    session.broker().reject(session.runId(), request.nodeId(), person, reason == null ? "" : reason.strip());
                    out.println("Rejected by " + person + ".");
                    return;
                } else if (lower.equals("s")) {
                    session.control().stop("stopped by " + person + " at the approval prompt", person);
                    return;
                } else if (lower.startsWith("v")) {
                    view(out, proposed, command);
                } else {
                    out.println("Type a, r, s, or v followed by an artifact number.");
                }
            } catch (IllegalStateException noLongerPending) {
                out.println("(This request is no longer pending; the run may have been stopped.)");
                return;
            }
        }
    }

    private static void view(PrintStream out, List<ProducedArtifact> proposed, String command) {
        try {
            int index = Integer.parseInt(command.substring(1).strip()) - 1;
            ProducedArtifact artifact = proposed.get(index);
            out.println("---- " + artifact.name() + " ----");
            artifact.content().lines().limit(VIEW_LINES).forEach(out::println);
            long total = artifact.content().lines().count();
            if (total > VIEW_LINES) {
                out.println("... (" + (total - VIEW_LINES) + " more lines)");
            }
            out.println("---- end ----");
        } catch (RuntimeException e) {
            out.println("Give an artifact number between 1 and " + proposed.size() + ", for example: v 1");
        }
    }

    /** Empties whatever is waiting to be read, and says so, because a silently dropped answer looks like a hang. */
    private void discardTypedAhead(PrintStream out) {
        if (!discardTypedAhead) {
            return;
        }
        int ignored = 0;
        try {
            int next = 0;
            while (next >= 0 && in.ready()) {
                next = in.read();
                if (next == '\n') {
                    ignored++;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (ignored > 0) {
            out.println("(Ignored " + ignored + " line(s) typed before this question appeared. Please answer now.)");
        }
    }

    private String readLine() {
        try {
            return in.readLine();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
