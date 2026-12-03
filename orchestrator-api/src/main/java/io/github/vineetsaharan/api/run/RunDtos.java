package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Request and response shapes of the API; see specs/orchestrator-api.yaml. */
public final class RunDtos {

    private RunDtos() {
    }

    public record StartRun(String scenario, String request) { }

    public record Decision(String decision, String comment) { }

    public record Answers(Map<String, String> answers) {

        /** Copied in the order given. A missing map stays null: the service answers that with a 400, not a crash. */
        public Answers {
            answers = answers == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(answers));
        }
    }

    public record StopRequest(String reason) { }

    public record RunSummary(String id, String scenario, String state, String reason, Instant startedAt, Instant finishedAt,
                             boolean waitingOnPerson) { }

    public record NodeView(String id, String description, List<String> dependsOn, boolean highImpact, String state) {

        public NodeView {
            dependsOn = List.copyOf(dependsOn);
        }
    }

    public record ProposedView(String name, String content) { }

    public record ApprovalView(String nodeId, String requestedBy, Instant requestedAt, String planSummary, List<ProposedView> proposed) {

        public ApprovalView {
            proposed = List.copyOf(proposed);
        }
    }

    public record QuestionView(String id, String text, String context, List<String> options) {

        public QuestionView {
            options = List.copyOf(options);
        }
    }

    public record QuestionSetView(String nodeId, String askedBy, Instant requestedAt, List<QuestionView> questions) {

        public QuestionSetView {
            questions = List.copyOf(questions);
        }
    }

    public record RunDetail(String id, String scenario, String state, String reason, Instant startedAt, Instant finishedAt,
                            boolean waitingOnPerson, List<NodeView> nodes, List<ApprovalView> approvals,
                            List<QuestionSetView> questions, int auditEntries, Boolean auditChainValid,
                            ReliabilityMetrics metrics) {

        public RunDetail {
            nodes = List.copyOf(nodes);
            approvals = List.copyOf(approvals);
            questions = List.copyOf(questions);
        }
    }

    public record AuditEntry(long seq, Instant timestamp, String type, String nodeId, String actor, Map<String, String> data,
                             String hash) {

        /** Copied in the order given, which is the audit record's own sorted order. */
        public AuditEntry {
            data = Collections.unmodifiableMap(new LinkedHashMap<>(data));
        }
    }
}
