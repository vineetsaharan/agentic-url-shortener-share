package io.github.vineetsaharan.api.store;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.persistence.RunRecord;
import io.github.vineetsaharan.orchestrator.persistence.RunSnapshot;
import io.github.vineetsaharan.orchestrator.persistence.StoredNode;
import io.github.vineetsaharan.orchestrator.persistence.StoredRunStatus;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import io.github.vineetsaharan.orchestrator.util.Hashing;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The journal against the real migrations. The tests are written once here and run on two databases by the subclasses: H2 in PostgreSQL
 * mode (fast, always) and a real PostgreSQL in Docker.
 */
abstract class AbstractJdbcRunJournalTest {

    private static final Instant T0 = Instant.parse("2026-10-24T12:00:00Z");

    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private JdbcRunJournal journal;

    /** An empty database nothing else is using. A data source that is {@link AutoCloseable} is closed after each test. */
    abstract DataSource emptyDatabase();

    @BeforeEach
    void freshDatabase() {
        dataSource = emptyDatabase();
        Flyway.configure().dataSource(dataSource).locations("classpath:db/orchestrator").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        journal = new JdbcRunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }

    @AfterEach
    void closeDatabase() throws Exception {
        if (dataSource instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }

    private static RunRecord run(String id, Instant at) {
        return RunRecord.started(id, "greenfield", "", "alice", at, "runs/" + id);
    }

    private static ArtifactVersion version(String name, int number, String content, List<ArtifactRef> inputs) {
        return new ArtifactVersion(name, number, content, Hashing.sha256Hex(content), "agent", NodeId.of("design"), inputs,
                "because", T0.plusSeconds(number));
    }

    private static StoredNode node(String id, NodeState state, String... dependsOn) {
        return new StoredNode(NodeId.of(id), "does " + id, java.util.Arrays.stream(dependsOn).map(NodeId::of).toList(), id.equals("design"),
                state, "reason for " + state, T0);
    }

    // ------------------------------------------------------------ runs

    /** The CHECK constraints are the database's own guard against a bad value; they must still fire after V2 rewrote them. */
    @Test
    void theDatabaseItselfRefusesAStatusOrScenarioOrNodeStateItDoesNotKnow() {
        journal.register(run("known", T0));
        String insertRun = "INSERT INTO runs (run_id, scenario, request, started_by, started_at, run_directory, status, reason, resume_count) "
                + "VALUES (?, ?, 'r', 'alice', CURRENT_TIMESTAMP, 'd', ?, 'why', 0)";

        assertThat(jdbc.update(insertRun, "ok", "ambiguous", "RUNNING")).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(insertRun, "bad-status", "greenfield", "BOGUS"))
                .hasMessageContaining("runs_status_known");
        assertThatThrownBy(() -> jdbc.update(insertRun, "bad-scenario", "nonsense", "RUNNING"))
                .hasMessageContaining("runs_scenario_known");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO run_nodes (run_id, node_id, description, depends_on, high_impact, state, reason, "
                + "updated_at) VALUES ('known', 'n', 'd', '', FALSE, 'BOGUS', 'why', CURRENT_TIMESTAMP)"))
                .hasMessageContaining("run_nodes_state_known");
    }

    @Test
    void aRunRoundTripsExactly() {
        RunRecord stored = new RunRecord("r1", "ambiguous", "Make login more secure", "alice", T0, "runs/r1",
                StoredRunStatus.STOPPED, "stopped by bob", T0.plusSeconds(90), 2);
        journal.register(stored);

        assertThat(journal.find("r1")).contains(stored);
    }

    @Test
    void aRunIdCanOnlyBeUsedOnceAndUnknownRunsAreReported() {
        journal.register(run("r1", T0));

        assertThatThrownBy(() -> journal.register(run("r1", T0))).isInstanceOf(IllegalStateException.class);
        assertThat(journal.find("nope")).isEmpty();
        assertThatThrownBy(() -> journal.load("nope")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> journal.finish("nope", StoredRunStatus.FAILED, "", T0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> journal.nodeState("nope", node("a", NodeState.RUNNING))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void theDatabaseRefusesAScenarioOrStatusItDoesNotKnow() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO runs VALUES ('x','sideways','','a',CURRENT_TIMESTAMP,'d','RUNNING','',NULL,0)"))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO runs VALUES ('x','greenfield','','a',CURRENT_TIMESTAMP,'d','MAYBE','',NULL,0)"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void runsAreListedNewestFirst() {
        journal.register(run("old", T0));
        journal.register(run("new", T0.plusSeconds(60)));

        assertThat(journal.runs()).extracting(RunRecord::runId).containsExactly("new", "old");
    }

    @Test
    void finishingARunRecordsHowItEnded() {
        journal.register(run("r1", T0));

        journal.finish("r1", StoredRunStatus.FAILED, "node build failed", T0.plusSeconds(5));

        RunRecord run = journal.find("r1").orElseThrow();
        assertThat(run.status()).isEqualTo(StoredRunStatus.FAILED);
        assertThat(run.reason()).isEqualTo("node build failed");
        assertThat(run.finishedAt()).isEqualTo(T0.plusSeconds(5));
    }

    @Test
    void aVeryLongReasonIsCutInsteadOfFailingTheWrite() {
        journal.register(run("r1", T0));

        journal.finish("r1", StoredRunStatus.FAILED, "x".repeat(50_000), T0);

        assertThat(journal.find("r1").orElseThrow().reason()).hasSizeLessThanOrEqualTo(2000).endsWith("…");
    }

    // ------------------------------------------------------------ startup recovery and resume

    @Test
    void onlyRunsStillMarkedRunningAreInterruptedAtStartup() {
        journal.register(run("alive", T0));
        journal.register(run("done", T0.plusSeconds(1)));
        journal.finish("done", StoredRunStatus.SUCCEEDED, "", T0.plusSeconds(2));

        List<RunRecord> marked = journal.markAllRunningInterrupted("process restarted");

        assertThat(marked).extracting(RunRecord::runId).containsExactly("alive");
        assertThat(journal.find("alive").orElseThrow().status()).isEqualTo(StoredRunStatus.INTERRUPTED);
        assertThat(journal.find("done").orElseThrow().status()).isEqualTo(StoredRunStatus.SUCCEEDED);
        assertThat(journal.markAllRunningInterrupted("again")).as("nothing is left to mark").isEmpty();
    }

    @Test
    void resumingClaimsTheRunAndCountsIt() {
        journal.register(run("r1", T0));
        journal.markAllRunningInterrupted("restart");

        RunRecord resumed = journal.markResumed("r1");

        assertThat(resumed.status()).isEqualTo(StoredRunStatus.RUNNING);
        assertThat(resumed.resumeCount()).isEqualTo(1);
        assertThat(resumed.reason()).isEmpty();
        assertThat(resumed.finishedAt()).isNull();
    }

    @Test
    void ofManyConcurrentResumesExactlyOneWins() throws Exception {
        journal.register(run("r1", T0));
        journal.markAllRunningInterrupted("restart");
        int contenders = 8;
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(contenders)) {
            for (int i = 0; i < contenders; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    try {
                        journal.markResumed("r1");
                        return true;
                    } catch (IllegalStateException lost) {
                        return false;
                    }
                }));
            }
            go.countDown();
            long winners = 0;
            for (Future<Boolean> result : results) {
                winners += result.get() ? 1 : 0;
            }
            assertThat(winners).isEqualTo(1);
        }
        assertThat(journal.find("r1").orElseThrow().resumeCount()).isEqualTo(1);
    }

    @Test
    void aFinishedOrFailedRunCannotBeResumedAndAnUnknownOneIsReported() {
        journal.register(run("r1", T0));
        journal.finish("r1", StoredRunStatus.FAILED, "node failed", T0);

        assertThatThrownBy(() -> journal.markResumed("r1")).isInstanceOf(IllegalStateException.class).hasMessageContaining("FAILED");
        assertThatThrownBy(() -> journal.markResumed("nope")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRefusedResumeReturnsTheRunToInterrupted() {
        journal.register(run("r1", T0));
        journal.markAllRunningInterrupted("restart");
        journal.markResumed("r1");

        journal.markInterrupted("r1", "resume refused: audit log failed verification");

        RunRecord run = journal.find("r1").orElseThrow();
        assertThat(run.status()).isEqualTo(StoredRunStatus.INTERRUPTED);
        assertThat(run.reason()).startsWith("resume refused");
        assertThat(journal.markResumed("r1").resumeCount()).as("it can be tried again").isEqualTo(2);
    }

    // ------------------------------------------------------------ nodes

    @Test
    void theLatestStateOfANodeWinsAndKeepsItsDefinition() {
        journal.register(run("r1", T0));
        journal.nodeState("r1", node("build", NodeState.PENDING, "design", "impl"));
        journal.nodeState("r1", node("build", NodeState.RUNNING, "design", "impl"));
        journal.nodeState("r1", node("build", NodeState.SUCCEEDED, "design", "impl"));
        journal.nodeState("r1", node("design", NodeState.AWAITING_APPROVAL));

        RunSnapshot snapshot = journal.load("r1");

        assertThat(snapshot.nodes()).hasSize(2);
        assertThat(snapshot.states()).containsEntry(NodeId.of("build"), NodeState.SUCCEEDED)
                .containsEntry(NodeId.of("design"), NodeState.AWAITING_APPROVAL);
        StoredNode build = snapshot.nodes().stream().filter(n -> n.id().value().equals("build")).findFirst().orElseThrow();
        assertThat(build.dependsOn()).containsExactlyInAnyOrder(NodeId.of("design"), NodeId.of("impl"));
        assertThat(build.description()).isEqualTo("does build");
        snapshot.nodes().stream().filter(n -> n.id().value().equals("design")).forEach(n -> assertThat(n.highImpact()).isTrue());
    }

    @Test
    void manyThreadsReportingTheSameNodeNeverFail() throws Exception {
        journal.register(run("r1", T0));
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                futures.add(pool.submit(() -> journal.nodeState("r1", node("build", NodeState.RUNNING))));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }
        assertThat(journal.load("r1").nodes()).hasSize(1);
    }

    // ------------------------------------------------------------ artifacts

    @Test
    void artifactsRoundTripWithTheirLineageAndMultilineContent() {
        journal.register(run("r1", T0));
        ArtifactVersion spec = version("requirements-spec", 1, "line one\nline two\r\n\"quoted\" 'text' — ünïcode", List.of());
        ArtifactVersion design = version("design-doc", 1, "design", List.of(spec.ref()));
        ArtifactVersion assembly = version("assembly-manifest", 1, "files",
                List.of(spec.ref(), design.ref(), new ArtifactRef("shortener-service/src/main/java/a@b/Name.java", 3)));

        journal.artifact("r1", spec);
        journal.artifact("r1", design);
        journal.artifact("r1", assembly);

        List<ArtifactVersion> loaded = journal.load("r1").artifacts();
        assertThat(loaded).hasSize(3);
        ArtifactVersion back = loaded.stream().filter(v -> v.name().equals("assembly-manifest")).findFirst().orElseThrow();
        assertThat(back.inputs()).as("names containing @ survive").containsExactlyElementsOf(assembly.inputs());
        assertThat(loaded.stream().filter(v -> v.name().equals("requirements-spec")).findFirst().orElseThrow().content())
                .isEqualTo(spec.content());
        assertThat(back.createdAt()).isEqualTo(assembly.createdAt().truncatedTo(ChronoUnit.MICROS));
    }

    @Test
    void storingTheSameVersionTwiceKeepsOneAndLargeContentFits() {
        journal.register(run("r1", T0));
        ArtifactVersion big = version("generated/Big.java", 1, "x".repeat(2_000_000), List.of());

        journal.artifact("r1", big);
        journal.artifact("r1", big);

        assertThat(journal.load("r1").artifacts()).hasSize(1);
        assertThat(journal.load("r1").artifacts().get(0).content()).hasSize(2_000_000);
    }

    @Test
    void whatTheJournalHoldsRestoresIntoAnArtifactStore() {
        journal.register(run("r1", T0));
        ArtifactVersion v1 = version("spec", 1, "one", List.of());
        ArtifactVersion v2 = version("spec", 2, "two", List.of());
        ArtifactVersion design = version("design", 1, "d", List.of(v2.ref()));
        journal.artifact("r1", v1);
        journal.artifact("r1", v2);
        journal.artifact("r1", design);

        InMemoryArtifactStore store = new InMemoryArtifactStore(Clock.systemUTC());
        store.restore(journal.load("r1").artifacts());

        assertThat(store.latest("spec").orElseThrow().content()).isEqualTo("two");
        assertThat(store.lineage(design.ref())).extracting(ArtifactVersion::content).containsExactly("two");
    }

    @Test
    void contentEditedInTheDatabaseIsRefusedWhenItIsRestored() {
        journal.register(run("r1", T0));
        journal.artifact("r1", version("spec", 1, "approved text", List.of()));
        jdbc.update("UPDATE run_artifacts SET content = 'someone changed this' WHERE run_id = 'r1'");

        List<ArtifactVersion> loaded = journal.load("r1").artifacts();

        assertThatThrownBy(() -> new InMemoryArtifactStore(Clock.systemUTC()).restore(loaded))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("hash");
    }

    @Test
    void deletingARunRemovesItsNodesAndArtifacts() {
        journal.register(run("r1", T0));
        journal.nodeState("r1", node("build", NodeState.RUNNING));
        journal.artifact("r1", version("spec", 1, "one", List.of()));

        jdbc.update("DELETE FROM runs WHERE run_id = 'r1'");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM run_nodes", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM run_artifacts", Integer.class)).isZero();
    }
}
