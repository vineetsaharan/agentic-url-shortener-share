package io.github.vineetsaharan.cli;

import io.github.vineetsaharan.agents.workflow.BrownfieldWorkflows;
import io.github.vineetsaharan.agents.workflow.SdlcWorkflows;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactStore;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.audit.AuditRecord;
import io.github.vineetsaharan.orchestrator.audit.ChainVerification;
import io.github.vineetsaharan.orchestrator.engine.RunReport;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.NodeSpec;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Writes the engineering summary of a run in Markdown. Every figure comes from the audit log, the artifact store or
 * the metrics derived from them, so the report cannot say anything the evidence does not.
 */
final class RunSummaryWriter {

    private RunSummaryWriter() {
    }

    static String render(RunReport report, WorkflowGraph graph, ArtifactStore store, List<AuditRecord> audit,
                         ReliabilityMetrics metrics, ChainVerification verification, String headHash) {
        StringBuilder md = new StringBuilder();
        md.append("# Run report: ").append(report.runId()).append("\n\n");
        md.append("| | |\n|---|---|\n");
        md.append("| Result | **").append(report.status()).append("** |\n");
        if (!report.reason().isBlank()) {
            md.append("| Reason | ").append(escape(report.reason())).append(" |\n");
        }
        md.append("| Started | ").append(report.startedAt()).append(" |\n");
        md.append("| Duration | ").append(human(report.duration())).append(" |\n\n");

        md.append("## Plan and outcome\n\n");
        md.append("| Step | What | High-impact | Final state | Attempts |\n|---|---|---|---|---|\n");
        for (NodeId id : graph.topologicalOrder()) {
            NodeSpec spec = graph.node(id);
            long attempts = audit.stream()
                    .filter(r -> r.type().equals("ATTEMPT_STARTED") && id.value().equals(r.nodeId())).count();
            md.append("| ").append(id).append(" | ").append(escape(spec.description())).append(" | ")
                    .append(spec.highImpact() ? "yes" : "no").append(" | ").append(report.nodeStates().get(id))
                    .append(" | ").append(attempts).append(" |\n");
        }

        appendAdaptivePlan(md, audit);

        md.append("\n## Human oversight\n\n");
        List<AuditRecord> decisions = audit.stream()
                .filter(r -> r.type().equals("APPROVAL_GRANTED") || r.type().equals("APPROVAL_REJECTED")).toList();
        if (decisions.isEmpty()) {
            md.append("No approval decisions were recorded.\n");
        } else {
            md.append("| Step | Decision | By | Comment |\n|---|---|---|---|\n");
            for (AuditRecord r : decisions) {
                md.append("| ").append(r.nodeId()).append(" | ")
                        .append(r.type().equals("APPROVAL_GRANTED") ? "approved" : "rejected").append(" | ")
                        .append(r.actor()).append(" | ").append(escape(r.data().getOrDefault("comment", ""))).append(" |\n");
            }
        }
        boolean automatic = decisions.stream().anyMatch(r -> r.actor().equals(AutoReviewer.APPROVER));
        if (automatic) {
            md.append("\n> **Warning:** some approvals above were granted automatically in demo mode. They are not human review.\n");
        }

        md.append("\n## Guardrails and policy findings\n\n");
        List<AuditRecord> findings = audit.stream()
                .filter(r -> r.type().equals("GATE_FAILED") || r.type().equals("APPROVAL_ESCALATED")).toList();
        if (findings.isEmpty()) {
            md.append("No gate failed and nothing was escalated.\n");
        } else {
            md.append("| Step | Outcome | Gate | Detail |\n|---|---|---|---|\n");
            for (AuditRecord r : findings) {
                md.append("| ").append(r.nodeId()).append(" | ")
                        .append(r.type().equals("GATE_FAILED") ? "blocked" : "escalated to a human").append(" | ")
                        .append(r.data().getOrDefault("gate", "")).append(" | ")
                        .append(escape(summarise(r.data().getOrDefault("message", "")))).append(" |\n");
            }
        }

        md.append("\n## Artifacts\n\n");
        md.append("Documents and records (each is written to `artifacts/` in the run folder):\n\n");
        md.append("| Artifact | Version | Produced by | Step | Content hash | Inputs |\n|---|---|---|---|---|---|\n");
        Map<String, Integer> generatedFiles = new TreeMap<>();
        for (String name : store.names()) {
            for (ArtifactVersion v : store.history(name)) {
                if (isGeneratedFile(v.name())) {
                    generatedFiles.merge(v.producedBy() + " (" + v.producerNode() + ")", 1, Integer::sum);
                    continue;
                }
                md.append("| `").append(v.name()).append("` | ").append(v.version()).append(" | ").append(v.producedBy())
                        .append(" | ").append(v.producerNode()).append(" | ").append(v.contentHash(), 0, 12)
                        .append(" | ").append(v.inputs().size()).append(" |\n");
            }
        }
        // Greenfield and change runs name their manifest differently, and a run stopped early has neither.
        String listedIn = Stream.of(BrownfieldWorkflows.CHANGE_MANIFEST, SdlcWorkflows.MANIFEST)
                .filter(name -> store.names().contains(name))
                .findFirst().map(name -> " (listed with hashes in `" + name + "`)").orElse("");
        md.append("\nGenerated source, test and configuration files").append(listedIn).append(":\n\n");
        md.append("| Produced by | Files |\n|---|---|\n");
        generatedFiles.forEach((producer, count) -> md.append("| ").append(producer).append(" | ").append(count).append(" |\n"));

        md.append("\n## Reliability\n\n");
        md.append("- Success rate: ").append(percent(metrics.successRate())).append(" (").append(metrics.runsSucceeded())
                .append(" of ").append(metrics.runsSucceeded() + metrics.runsFailed() + metrics.runsStopped()).append(" finished runs)\n");
        md.append("- Node executions: ").append(metrics.nodeExecutions()).append(", attempts: ").append(metrics.attempts())
                .append(", failed attempts: ").append(metrics.failedAttempts()).append("\n");
        md.append("- Retries: ").append(metrics.retries()).append(" (rate ").append(percent(metrics.retryRate())).append(")")
                .append(", rollbacks: ").append(metrics.rollbacks()).append(", fallbacks: ").append(metrics.fallbacksUsed())
                .append(", safe-stops: ").append(metrics.safeStops()).append("\n");
        md.append("- Mean time to recovery: ").append(metrics.mttr() == null ? "n/a (nothing failed and recovered)" : human(metrics.mttr())).append("\n");
        md.append("- End-to-end latency: ").append(human(metrics.endToEndLatency().max()))
                .append("; excluding time waiting for humans: ").append(human(metrics.activeLatency().max())).append("\n");
        md.append("- Time spent waiting for approvals, added up across steps (overlapping waits count more than once): ")
                .append(human(metrics.approvalWait())).append("\n");

        md.append("\n## Audit trail\n\n");
        md.append("- Entries: ").append(audit.size()).append("\n");
        md.append("- Hash chain: ").append(verification.valid() ? "verified" : "BROKEN at entry " + verification.firstBadSeq()
                + " (" + verification.problem() + ")").append("\n");
        md.append("- Head hash: `").append(headHash).append("`\n");
        md.append("\nStore the head hash somewhere the run's operator cannot edit; it is what makes truncation of the log's end detectable.\n");
        return md.toString();
    }

    /** The parts of a run that were decided while it ran: skipped steps, questions to a person, and plan growth. */
    private static void appendAdaptivePlan(StringBuilder md, List<AuditRecord> audit) {
        List<AuditRecord> skipped = audit.stream().filter(r -> r.type().equals("NODE_SKIPPED")).toList();
        List<AuditRecord> answered = audit.stream().filter(r -> r.type().equals("CLARIFICATION_ANSWERED")).toList();
        List<AuditRecord> extended = audit.stream().filter(r -> r.type().equals("PLAN_EXTENDED")).toList();
        if (skipped.isEmpty() && answered.isEmpty() && extended.isEmpty()) {
            return;
        }
        md.append("\n## Decisions made while the run was in progress\n\n");
        for (AuditRecord r : skipped) {
            md.append("- **").append(r.nodeId()).append(" was skipped**: ").append(escape(r.data().getOrDefault("reason", ""))).append('\n');
        }
        for (AuditRecord r : answered) {
            md.append("- **Questions at ").append(r.nodeId()).append(" were answered by ").append(r.actor()).append("**:\n");
            r.data().forEach((key, value) -> {
                if (key.startsWith("answer.")) {
                    md.append("  - ").append(key.substring("answer.".length())).append(": ").append(escape(value)).append('\n');
                }
            });
            if (r.actor().equals(AutoReviewer.ANSWERER)) {
                md.append("  > **Warning:** these answers were supplied automatically in demo mode. They are not a person's decision.\n");
            }
        }
        for (AuditRecord r : extended) {
            md.append("- **The plan grew at ").append(r.nodeId()).append("** because: ").append(escape(r.data().getOrDefault("reason", "")))
                    .append(" (decided from ").append(r.data().getOrDefault("because_of", "")).append("). Steps added, each shown to the approver first:\n");
            r.data().getOrDefault("plan", "").lines().forEach(line -> md.append("  - ").append(escape(line)).append('\n'));
        }
    }

    /** Files go to the workspace; documents and records stay in the artifact list. */
    static boolean isGeneratedFile(String artifactName) {
        return artifactName.startsWith("shortener-service/");
    }

    /** A policy message lists one finding per file; show the first and how many more there were. */
    static String summarise(String message) {
        String[] findings = message.split("; (?=\\[)");
        if (findings.length <= 1) {
            return message;
        }
        return findings[0] + " (and " + (findings.length - 1) + " more like it)";
    }

    private static String percent(double value) {
        return String.format(Locale.ROOT, "%.0f%%", value * 100);
    }

    private static String human(Duration d) {
        if (d.toMinutes() >= 1) {
            return d.toMinutes() + " min " + d.toSecondsPart() + " s";
        }
        return String.format(Locale.ROOT, "%.1f s", d.toMillis() / 1000.0);
    }

    private static String escape(String text) {
        return text.replace("|", "\\|").replace("\n", " ");
    }
}
