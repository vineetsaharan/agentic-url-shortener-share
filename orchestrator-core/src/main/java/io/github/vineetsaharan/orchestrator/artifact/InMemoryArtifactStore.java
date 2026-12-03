package io.github.vineetsaharan.orchestrator.artifact;

import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.util.Hashing;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Thread-safe in-memory {@link ArtifactStore}. Durable storage is a later concern; this class holds the
 * versioning and lineage rules so any backing store can reuse the same tests.
 */
public final class InMemoryArtifactStore implements ArtifactStore {

    private final Clock clock;
    private final Map<String, List<ArtifactVersion>> versions = new LinkedHashMap<>();

    public InMemoryArtifactStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized PutResult put(String name, String content, String producedBy, NodeId producerNode,
                                      List<ArtifactRef> inputs, String rationale) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Artifact name must not be blank");
        }
        if (content == null) {
            throw new IllegalArgumentException("Artifact content must not be null");
        }
        for (ArtifactRef input : inputs) {
            get(input);
        }
        String hash = Hashing.sha256Hex(content);
        List<ArtifactVersion> history = versions.computeIfAbsent(name, key -> new ArrayList<>());
        if (!history.isEmpty()) {
            ArtifactVersion latest = history.get(history.size() - 1);
            if (latest.contentHash().equals(hash) && latest.inputs().equals(inputs)) {
                return new PutResult(latest, false);
            }
        }
        ArtifactVersion created = new ArtifactVersion(name, history.size() + 1, content, hash, producedBy,
                producerNode, inputs, rationale, clock.instant());
        history.add(created);
        return new PutResult(created, true);
    }

    /**
     * Loads versions that were stored earlier, for a run that is being resumed. The store must be empty, versions of each
     * artifact must be consecutive from 1, and every version's hash must match its content, so a damaged or edited record is
     * refused instead of silently becoming the basis of further work.
     */
    public synchronized void restore(List<ArtifactVersion> saved) {
        if (!versions.isEmpty()) {
            throw new IllegalStateException("Only an empty store can be restored");
        }
        Map<String, List<ArtifactVersion>> loaded = new LinkedHashMap<>();
        for (ArtifactVersion version : saved) {
            if (!Hashing.sha256Hex(version.content()).equals(version.contentHash())) {
                throw new IllegalStateException("Stored artifact " + version.ref() + " does not match its recorded hash");
            }
            List<ArtifactVersion> history = loaded.computeIfAbsent(version.name(), key -> new ArrayList<>());
            if (version.version() != history.size() + 1) {
                throw new IllegalStateException("Stored versions of " + version.name() + " are not consecutive at "
                        + version.version());
            }
            history.add(version);
        }
        for (List<ArtifactVersion> history : loaded.values()) {
            for (ArtifactVersion version : history) {
                for (ArtifactRef input : version.inputs()) {
                    List<ArtifactVersion> source = loaded.get(input.name());
                    if (source == null || input.version() > source.size()) {
                        throw new IllegalStateException("Stored artifact " + version.ref() + " cites missing input " + input);
                    }
                }
            }
        }
        versions.putAll(loaded);
    }

    @Override
    public synchronized Optional<ArtifactVersion> latest(String name) {
        List<ArtifactVersion> history = versions.get(name);
        return history == null || history.isEmpty()
                ? Optional.empty()
                : Optional.of(history.get(history.size() - 1));
    }

    @Override
    public synchronized List<String> names() {
        return versions.entrySet().stream()
                .filter(entry -> !entry.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    @Override
    public synchronized ArtifactVersion get(ArtifactRef ref) {
        List<ArtifactVersion> history = versions.get(ref.name());
        if (history == null || ref.version() > history.size()) {
            throw new IllegalArgumentException("Unknown artifact version: " + ref);
        }
        return history.get(ref.version() - 1);
    }

    @Override
    public synchronized List<ArtifactVersion> history(String name) {
        return List.copyOf(versions.getOrDefault(name, List.of()));
    }

    @Override
    public synchronized List<ArtifactVersion> lineage(ArtifactRef ref) {
        get(ref);
        List<ArtifactVersion> ancestors = new ArrayList<>();
        Set<ArtifactRef> seen = new LinkedHashSet<>();
        Deque<ArtifactRef> queue = new ArrayDeque<>(get(ref).inputs());
        while (!queue.isEmpty()) {
            ArtifactRef next = queue.poll();
            if (seen.add(next)) {
                ArtifactVersion version = get(next);
                ancestors.add(version);
                queue.addAll(version.inputs());
            }
        }
        return ancestors;
    }

    @Override
    public synchronized List<ArtifactVersion> dependentsOf(ArtifactRef ref) {
        get(ref);
        Map<ArtifactRef, List<ArtifactVersion>> consumers = new HashMap<>();
        for (List<ArtifactVersion> history : versions.values()) {
            for (ArtifactVersion version : history) {
                for (ArtifactRef input : version.inputs()) {
                    consumers.computeIfAbsent(input, key -> new ArrayList<>()).add(version);
                }
            }
        }
        List<ArtifactVersion> result = new ArrayList<>();
        Set<ArtifactRef> seen = new LinkedHashSet<>();
        Deque<ArtifactRef> queue = new ArrayDeque<>(List.of(ref));
        while (!queue.isEmpty()) {
            for (ArtifactVersion consumer : consumers.getOrDefault(queue.poll(), List.of())) {
                if (seen.add(consumer.ref())) {
                    result.add(consumer);
                    queue.add(consumer.ref());
                }
            }
        }
        return result;
    }

    @Override
    public synchronized List<ArtifactRef> outdatedInputs(ArtifactRef ref) {
        List<ArtifactRef> outdated = new ArrayList<>();
        for (ArtifactRef input : get(ref).inputs()) {
            ArtifactVersion used = get(input);
            ArtifactVersion latest = latest(input.name()).orElseThrow();
            if (!latest.contentHash().equals(used.contentHash())) {
                outdated.add(input);
            }
        }
        return outdated;
    }
}
