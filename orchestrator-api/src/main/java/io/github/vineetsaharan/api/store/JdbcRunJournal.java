package io.github.vineetsaharan.api.store;

import io.github.vineetsaharan.orchestrator.artifact.ArtifactRef;
import io.github.vineetsaharan.orchestrator.artifact.ArtifactVersion;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.persistence.RunJournal;
import io.github.vineetsaharan.orchestrator.persistence.RunRecord;
import io.github.vineetsaharan.orchestrator.persistence.RunSnapshot;
import io.github.vineetsaharan.orchestrator.persistence.StoredNode;
import io.github.vineetsaharan.orchestrator.persistence.StoredRunStatus;
import io.github.vineetsaharan.orchestrator.run.NodeState;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * {@link RunJournal} on a relational database (PostgreSQL, or H2 in PostgreSQL mode for local use). The SQL is deliberately
 * plain: no vendor upserts, so the same statements and migrations run on both.
 *
 * <p>Free text is cut to its column size instead of failing. A journal write that throws makes the engine safe-stop the
 * run, and a long failure message must not be able to do that.
 */
@Repository
public class JdbcRunJournal implements RunJournal {

    private static final int REASON_LIMIT = 2000;
    private static final int DESCRIPTION_LIMIT = 500;
    private static final int REQUEST_LIMIT = 500;
    private static final String INPUT_SEPARATOR = "\n";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcRunJournal(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    // ------------------------------------------------------------------ writing

    @Override
    public void register(RunRecord run) {
        try {
            jdbc.update("INSERT INTO runs (run_id, scenario, request, started_by, started_at, run_directory, status, reason, "
                            + "finished_at, resume_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    run.runId(), run.scenario(), cut(run.request(), REQUEST_LIMIT), run.startedBy(), timestamp(run.startedAt()),
                    run.directory(), run.status().name(), cut(run.reason(), REASON_LIMIT), timestamp(run.finishedAt()),
                    run.resumeCount());
        } catch (DuplicateKeyException e) {
            throw new IllegalStateException("Run already exists: " + run.runId(), e);
        }
    }

    @Override
    public void nodeState(String runId, StoredNode node) {
        String dependsOn = String.join(",", node.dependsOn().stream().map(NodeId::value).toList());
        Object[] values = {cut(node.description(), DESCRIPTION_LIMIT), cut(dependsOn, REASON_LIMIT), node.highImpact(),
                node.state().name(), cut(node.reason(), REASON_LIMIT), timestamp(node.updatedAt())};
        int updated = jdbc.update("UPDATE run_nodes SET description = ?, depends_on = ?, high_impact = ?, state = ?, "
                        + "reason = ?, updated_at = ? WHERE run_id = ? AND node_id = ?",
                append(values, runId, node.id().value()));
        if (updated == 0) {
            try {
                jdbc.update("INSERT INTO run_nodes (description, depends_on, high_impact, state, reason, updated_at, run_id, "
                        + "node_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", append(values, runId, node.id().value()));
            } catch (DuplicateKeyException lostTheRace) {
                jdbc.update("UPDATE run_nodes SET description = ?, depends_on = ?, high_impact = ?, state = ?, "
                        + "reason = ?, updated_at = ? WHERE run_id = ? AND node_id = ?", append(values, runId, node.id().value()));
            }
        }
    }

    @Override
    public void artifact(String runId, ArtifactVersion version) {
        String inputs = String.join(INPUT_SEPARATOR, version.inputs().stream().map(ref -> ref.name() + "@" + ref.version()).toList());
        try {
            jdbc.update("INSERT INTO run_artifacts (run_id, name, version, content, content_hash, produced_by, producer_node, "
                            + "inputs, rationale, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    runId, version.name(), version.version(), version.content(), version.contentHash(), version.producedBy(),
                    version.producerNode() == null ? null : version.producerNode().value(), inputs,
                    cut(version.rationale(), REASON_LIMIT), timestamp(version.createdAt()));
        } catch (DuplicateKeyException alreadyStored) {
            // versions are immutable, so the stored one is the same one
        }
    }

    @Override
    public void finish(String runId, StoredRunStatus status, String reason, Instant at) {
        int updated = jdbc.update("UPDATE runs SET status = ?, reason = ?, finished_at = ? WHERE run_id = ?",
                status.name(), cut(reason, REASON_LIMIT), timestamp(at), runId);
        requireRow(updated, runId);
    }

    @Override
    public RunRecord markResumed(String runId) {
        // One statement checks the status and claims the run, so two resumes of the same run cannot both succeed.
        int claimed = jdbc.update("UPDATE runs SET status = 'RUNNING', reason = '', finished_at = NULL, "
                + "resume_count = resume_count + 1 WHERE run_id = ? AND status IN ('INTERRUPTED', 'STOPPED')", runId);
        if (claimed == 0) {
            RunRecord run = find(runId).orElseThrow(() -> new IllegalArgumentException("Unknown run: " + runId));
            throw new IllegalStateException("Run " + runId + " is " + run.status() + " and cannot be resumed");
        }
        return find(runId).orElseThrow();
    }

    @Override
    public void markInterrupted(String runId, String reason) {
        requireRow(jdbc.update("UPDATE runs SET status = 'INTERRUPTED', reason = ?, finished_at = NULL WHERE run_id = ?",
                cut(reason, REASON_LIMIT), runId), runId);
    }

    @Override
    public List<RunRecord> markAllRunningInterrupted(String reason) {
        return transactions.execute(status -> {
            List<RunRecord> running = jdbc.query("SELECT * FROM runs WHERE status = 'RUNNING' ORDER BY started_at", RUN);
            jdbc.update("UPDATE runs SET status = 'INTERRUPTED', reason = ?, finished_at = NULL WHERE status = 'RUNNING'",
                    cut(reason, REASON_LIMIT));
            return running.stream().map(run -> run.withStatus(StoredRunStatus.INTERRUPTED, reason, null)).toList();
        });
    }

    // ------------------------------------------------------------------ reading

    @Override
    public Optional<RunRecord> find(String runId) {
        return jdbc.query("SELECT * FROM runs WHERE run_id = ?", RUN, runId).stream().findFirst();
    }

    @Override
    public List<RunRecord> runs() {
        return jdbc.query("SELECT * FROM runs ORDER BY started_at DESC, run_id", RUN);
    }

    @Override
    public RunSnapshot load(String runId) {
        return transactions.execute(status -> {
            RunRecord run = find(runId).orElseThrow(() -> new IllegalArgumentException("Unknown run: " + runId));
            List<StoredNode> nodes = jdbc.query("SELECT * FROM run_nodes WHERE run_id = ? ORDER BY updated_at, node_id", NODE, runId);
            List<ArtifactVersion> artifacts = jdbc.query(
                    "SELECT * FROM run_artifacts WHERE run_id = ? ORDER BY name, version", ARTIFACT, runId);
            return new RunSnapshot(run, nodes, artifacts);
        });
    }

    // ------------------------------------------------------------------ mapping

    private static final RowMapper<RunRecord> RUN = (rs, row) -> new RunRecord(rs.getString("run_id"), rs.getString("scenario"),
            rs.getString("request"), rs.getString("started_by"), instant(rs, "started_at"), rs.getString("run_directory"),
            StoredRunStatus.valueOf(rs.getString("status")), rs.getString("reason"), instant(rs, "finished_at"),
            rs.getInt("resume_count"));

    private static final RowMapper<StoredNode> NODE = (rs, row) -> {
        String dependsOn = rs.getString("depends_on");
        List<NodeId> dependencies = dependsOn.isBlank() ? List.of()
                : Arrays.stream(dependsOn.split(",")).map(NodeId::of).toList();
        return new StoredNode(NodeId.of(rs.getString("node_id")), rs.getString("description"), dependencies,
                rs.getBoolean("high_impact"), NodeState.valueOf(rs.getString("state")), rs.getString("reason"),
                instant(rs, "updated_at"));
    };

    private static final RowMapper<ArtifactVersion> ARTIFACT = (rs, row) -> {
        String stored = rs.getString("inputs");
        List<ArtifactRef> inputs = stored.isEmpty() ? List.of()
                : Arrays.stream(stored.split(INPUT_SEPARATOR)).map(JdbcRunJournal::ref).toList();
        String producer = rs.getString("producer_node");
        return new ArtifactVersion(rs.getString("name"), rs.getInt("version"), rs.getString("content"),
                rs.getString("content_hash"), rs.getString("produced_by"), producer == null ? null : NodeId.of(producer), inputs,
                rs.getString("rationale"), instant(rs, "created_at"));
    };

    private static ArtifactRef ref(String text) {
        int at = text.lastIndexOf('@');
        return new ArtifactRef(text.substring(0, at), Integer.parseInt(text.substring(at + 1)));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static String cut(String text, int limit) {
        String value = text == null ? "" : text;
        return value.length() <= limit ? value : value.substring(0, limit - 1) + "…";
    }

    private static Object[] append(Object[] values, Object... more) {
        Object[] all = Arrays.copyOf(values, values.length + more.length);
        System.arraycopy(more, 0, all, values.length, more.length);
        return all;
    }

    private static void requireRow(int updated, String runId) {
        if (updated == 0) {
            throw new IllegalArgumentException("Unknown run: " + runId);
        }
    }
}
