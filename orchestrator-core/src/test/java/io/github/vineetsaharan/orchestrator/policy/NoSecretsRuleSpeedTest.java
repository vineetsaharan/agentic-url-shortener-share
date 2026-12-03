package io.github.vineetsaharan.orchestrator.policy;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.policy.rules.NoSecretsRule;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * The secrets rule runs on everything an agent writes, so an input crafted to make a pattern backtrack for minutes would stall the
 * whole run. Static analysis flagged the patterns as possible regular-expression denial of service; these inputs are the ones that
 * would hurt, a megabyte each, and each must finish well inside the limit.
 */
class NoSecretsRuleSpeedTest {

    private static final Duration LIMIT = Duration.ofSeconds(5);
    private static final int SIZE = 1_000_000;

    private final InMemoryArtifactStore store = new InMemoryArtifactStore(Clock.systemUTC());

    private void scan(String content) {
        GateContext context = new GateContext("run", NodeId.of("node"), store, List.of(ProducedArtifact.of("notes.md", content)));
        assertTimeoutPreemptively(LIMIT, () -> new NoSecretsRule().evaluate(context));
    }

    @Test
    void aVeryLongRunAfterThePrivateKeyHeaderDoesNotStallTheScan() {
        scan("-----BEGIN " + "A".repeat(SIZE));
        scan("-----BEGIN " + "A ".repeat(SIZE / 2));
    }

    @Test
    void aVeryLongValueThatNeverEndsLikeAnAssignmentDoesNotStallTheScan() {
        scan("token=" + "a".repeat(SIZE) + "!");
        scan("password: " + "x".repeat(SIZE) + "é");
        scan("api_key = '" + "k".repeat(SIZE));
    }

    @Test
    void manyKeywordsInARowDoNotMakeTheScanQuadratic() {
        scan("token=".repeat(SIZE / 6));
        scan("secret:\t".repeat(SIZE / 8));
    }

    @Test
    void aLongTokenLookalikeDoesNotStallTheScan() {
        scan("eyJ" + "a".repeat(SIZE));
        scan("eyJ" + "a".repeat(20) + ".eyJ" + "a".repeat(SIZE));
        scan("gh" + "p_" + "A".repeat(SIZE));
        scan("sk" + "-" + "a".repeat(SIZE) + "!");
    }
}
