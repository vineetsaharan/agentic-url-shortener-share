package io.github.vineetsaharan.orchestrator.audit;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.graph.WorkflowGraph;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import io.github.vineetsaharan.orchestrator.run.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileAuditLogTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private Path file;

    @BeforeEach
    void setUp() {
        file = dir.resolve("audit").resolve("run.jsonl");
    }

    private AuditRecord appendSample(AuditLog log, String type) {
        return log.append("run-1", type, "design", "design-agent", Map.of("k", "v"));
    }

    private List<String> lines() throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8);
    }

    private void writeLines(List<String> lines) throws IOException {
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    @Test
    void emptyLogIsValid() {
        FileAuditLog log = new FileAuditLog(file, CLOCK);

        assertThat(log.verify().valid()).isTrue();
        assertThat(log.records()).isEmpty();
        assertThat(log.headHash()).isEqualTo("0".repeat(64));
    }

    @Test
    void entriesAreChainedFromAGenesisHash() {
        FileAuditLog log = new FileAuditLog(file, CLOCK);

        AuditRecord first = appendSample(log, "A");
        AuditRecord second = appendSample(log, "B");

        assertThat(first.seq()).isZero();
        assertThat(first.prevHash()).isEqualTo("0".repeat(64));
        assertThat(second.seq()).isEqualTo(1);
        assertThat(second.prevHash()).isEqualTo(first.hash());
        assertThat(second.hash()).isNotEqualTo(first.hash()).hasSize(64);
        assertThat(log.headHash()).isEqualTo(second.hash());
        assertThat(log.verify()).isEqualTo(ChainVerification.ok(2));
    }

    @Test
    void hashDependsOnContent() {
        FileAuditLog a = new FileAuditLog(dir.resolve("a.jsonl"), CLOCK);
        FileAuditLog b = new FileAuditLog(dir.resolve("b.jsonl"), CLOCK);

        AuditRecord same1 = a.append("run-1", "T", null, "x", Map.of("k", "v"));
        AuditRecord same2 = b.append("run-1", "T", null, "x", Map.of("k", "v"));
        AuditRecord different = new FileAuditLog(dir.resolve("c.jsonl"), CLOCK)
                .append("run-1", "T", null, "x", Map.of("k", "w"));

        assertThat(same1.hash()).isEqualTo(same2.hash());
        assertThat(different.hash()).isNotEqualTo(same1.hash());
    }

    @Test
    void reopeningContinuesTheSameChain() {
        FileAuditLog first = new FileAuditLog(file, CLOCK);
        appendSample(first, "A");
        AuditRecord second = appendSample(first, "B");

        FileAuditLog reopened = new FileAuditLog(file, CLOCK);
        AuditRecord third = appendSample(reopened, "C");

        assertThat(reopened.records()).hasSize(3);
        assertThat(third.seq()).isEqualTo(2);
        assertThat(third.prevHash()).isEqualTo(second.hash());
        assertThat(reopened.verify().valid()).isTrue();
    }

    @Test
    void nullNodeIdSurvivesAWriteAndReload() {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        log.append("run-1", "RUN_STARTED", null, "orchestrator", Map.of());

        FileAuditLog reopened = new FileAuditLog(file, CLOCK);

        assertThat(reopened.records().get(0).nodeId()).isNull();
        assertThat(reopened.verify().valid()).isTrue();
    }

    @Test
    void editingAnEntryIsDetected() throws IOException {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        appendSample(log, "A");
        appendSample(log, "B");
        appendSample(log, "C");
        List<String> lines = new ArrayList<>(lines());
        lines.set(1, lines.get(1).replace("\"k\":\"v\"", "\"k\":\"tampered\""));
        writeLines(lines);

        ChainVerification result = log.verify();

        assertThat(result.valid()).isFalse();
        assertThat(result.firstBadSeq()).isEqualTo(1);
        assertThat(result.problem()).contains("modified");
    }

    @Test
    void deletingAMiddleEntryIsDetected() throws IOException {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        appendSample(log, "A");
        appendSample(log, "B");
        appendSample(log, "C");
        List<String> lines = new ArrayList<>(lines());
        lines.remove(1);
        writeLines(lines);

        ChainVerification result = log.verify();

        assertThat(result.valid()).isFalse();
        assertThat(result.firstBadSeq()).isEqualTo(1);
    }

    @Test
    void reorderingEntriesIsDetected() throws IOException {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        appendSample(log, "A");
        appendSample(log, "B");
        appendSample(log, "C");
        List<String> lines = new ArrayList<>(lines());
        Collections.swap(lines, 1, 2);
        writeLines(lines);

        assertThat(log.verify().valid()).isFalse();
    }

    @Test
    void garbageLineIsDetected() throws IOException {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        appendSample(log, "A");
        List<String> lines = new ArrayList<>(lines());
        lines.add("not json at all");
        writeLines(lines);

        ChainVerification result = log.verify();

        assertThat(result.valid()).isFalse();
        assertThat(result.firstBadSeq()).isEqualTo(1);
    }

    @Test
    void tamperedLogCannotBeReopenedForAppending() throws IOException {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        appendSample(log, "A");
        appendSample(log, "B");
        List<String> lines = new ArrayList<>(lines());
        lines.set(0, lines.get(0).replace("design-agent", "someone-else"));
        writeLines(lines);

        assertThatThrownBy(() -> new FileAuditLog(file, CLOCK))
                .isInstanceOf(AuditIntegrityException.class)
                .hasMessageContaining("seq 0");
    }

    @Test
    void concurrentAppendsKeepTheChainIntact() throws Exception {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int t = 0; t < 8; t++) {
            pool.submit(() -> {
                for (int i = 0; i < 25; i++) {
                    appendSample(log, "CONCURRENT");
                }
            });
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

        assertThat(log.records()).hasSize(200);
        assertThat(log.verify()).isEqualTo(ChainVerification.ok(200));
    }

    @Test
    void workflowTransitionsLandInTheLog() {
        FileAuditLog log = new FileAuditLog(file, CLOCK);
        WorkflowGraph graph = WorkflowGraph.builder()
                .node("a", "first", false)
                .node("b", "second", false, "a")
                .build();
        WorkflowRun run = new WorkflowRun("run-9", graph, CLOCK);
        run.addListener(new AuditingTransitionListener(log));

        run.promoteReady();
        run.transition(NodeId.of("a"), NodeState.RUNNING, "agent started");

        List<AuditRecord> records = log.records();
        assertThat(records).hasSize(2);
        assertThat(records.get(1).type()).isEqualTo("NODE_TRANSITION");
        assertThat(records.get(1).runId()).isEqualTo("run-9");
        assertThat(records.get(1).nodeId()).isEqualTo("a");
        assertThat(records.get(1).data())
                .containsEntry("from", "READY")
                .containsEntry("to", "RUNNING")
                .containsEntry("reason", "agent started");
        assertThat(log.verify().valid()).isTrue();
    }
}
