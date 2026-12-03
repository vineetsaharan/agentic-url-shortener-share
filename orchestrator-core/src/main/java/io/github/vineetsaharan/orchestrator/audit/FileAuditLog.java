package io.github.vineetsaharan.orchestrator.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.orchestrator.util.Hashing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Audit log stored as one JSON object per line. Each entry's hash is SHA-256 over an unambiguous JSON
 * array of its fields plus the previous entry's hash, so the file is verifiable by anyone with the
 * algorithm and nothing else.
 *
 * <p>Opening an existing file verifies it first and refuses to continue a log that is already broken.
 * Writes are synchronous (flushed to disk) because an audit trail that can be lost on a crash is not
 * an audit trail.
 */
public final class FileAuditLog implements AuditLog {

    static final String GENESIS_HASH = "0".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<TreeMap<String, String>> STRING_MAP = new TypeReference<>() { };

    private final Path file;
    private final Clock clock;
    private final List<AuditRecord> cache = new ArrayList<>();
    private long nextSeq;
    private String lastHash = GENESIS_HASH;

    public FileAuditLog(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create audit log directory for " + file, e);
        }
        if (Files.exists(file)) {
            Scan scan = scan();
            if (!scan.verification.valid()) {
                throw new AuditIntegrityException("Existing audit log failed verification at seq "
                        + scan.verification.firstBadSeq() + ": " + scan.verification.problem());
            }
            cache.addAll(scan.records);
            nextSeq = scan.records.size();
            lastHash = scan.records.isEmpty() ? GENESIS_HASH : scan.records.get(scan.records.size() - 1).hash();
        }
    }

    @Override
    public synchronized AuditRecord append(String runId, String type, String nodeId, String actor,
                                           Map<String, String> data) {
        Instant now = clock.instant();
        Map<String, String> sorted = new TreeMap<>(data);
        String hash = computeHash(nextSeq, now, runId, type, nodeId, actor, sorted, lastHash);
        AuditRecord record = new AuditRecord(nextSeq, now, runId, type, nodeId, actor, sorted, lastHash, hash);
        try {
            Files.writeString(file, toLine(record) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND,
                    StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot append to audit log " + file, e);
        }
        cache.add(record);
        nextSeq++;
        lastHash = hash;
        return record;
    }

    @Override
    public synchronized List<AuditRecord> records() {
        return List.copyOf(cache);
    }

    @Override
    public synchronized ChainVerification verify() {
        if (!Files.exists(file)) {
            return ChainVerification.ok(0);
        }
        return scan().verification;
    }

    @Override
    public synchronized String headHash() {
        return lastHash;
    }

    private record Scan(ChainVerification verification, List<AuditRecord> records) { }

    private Scan scan() {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read audit log " + file, e);
        }
        List<AuditRecord> records = new ArrayList<>();
        String previousHash = GENESIS_HASH;
        long expectedSeq = 0;
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            AuditRecord record;
            try {
                record = fromLine(line);
            } catch (IOException | RuntimeException e) {
                return new Scan(ChainVerification.broken(records.size(), expectedSeq,
                        "unreadable entry: " + e.getMessage()), records);
            }
            if (record.seq() != expectedSeq) {
                return new Scan(ChainVerification.broken(records.size(), expectedSeq,
                        "expected seq " + expectedSeq + " but found " + record.seq()
                                + " (entry removed, added or reordered)"), records);
            }
            if (!record.prevHash().equals(previousHash)) {
                return new Scan(ChainVerification.broken(records.size(), expectedSeq,
                        "previous-hash link is broken"), records);
            }
            String recomputed = computeHash(record.seq(), record.timestamp(), record.runId(), record.type(),
                    record.nodeId(), record.actor(), new TreeMap<>(record.data()), record.prevHash());
            if (!recomputed.equals(record.hash())) {
                return new Scan(ChainVerification.broken(records.size(), expectedSeq,
                        "entry content does not match its hash (entry was modified)"), records);
            }
            records.add(record);
            previousHash = record.hash();
            expectedSeq++;
        }
        return new Scan(ChainVerification.ok(records.size()), records);
    }

    static String computeHash(long seq, Instant timestamp, String runId, String type, String nodeId,
                              String actor, Map<String, String> sortedData, String prevHash) {
        List<Object> fields = Arrays.asList(seq, timestamp.toString(), runId, type, nodeId, actor,
                new TreeMap<>(sortedData), prevHash);
        try {
            return Hashing.sha256Hex(MAPPER.writeValueAsString(fields));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Audit record cannot be serialised", e);
        }
    }

    private static String toLine(AuditRecord record) throws IOException {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("seq", record.seq());
        json.put("timestamp", record.timestamp().toString());
        json.put("runId", record.runId());
        json.put("type", record.type());
        json.put("nodeId", record.nodeId());
        json.put("actor", record.actor());
        json.put("data", new TreeMap<>(record.data()));
        json.put("prevHash", record.prevHash());
        json.put("hash", record.hash());
        return MAPPER.writeValueAsString(json);
    }

    private static AuditRecord fromLine(String line) throws IOException {
        JsonNode node = MAPPER.readTree(line);
        Map<String, String> data = MAPPER.convertValue(node.get("data"), STRING_MAP);
        return new AuditRecord(
                node.get("seq").asLong(),
                Instant.parse(node.get("timestamp").asText()),
                text(node, "runId"),
                text(node, "type"),
                text(node, "nodeId"),
                text(node, "actor"),
                data,
                node.get("prevHash").asText(),
                node.get("hash").asText());
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
