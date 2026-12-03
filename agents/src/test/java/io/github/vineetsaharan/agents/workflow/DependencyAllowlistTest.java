package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.policy.Violation;
import io.github.vineetsaharan.orchestrator.policy.rules.DependencyAllowlistRule;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The dependency groups the workflows allow, checked through the real SEC-004 rule with the real allowlist. */
class DependencyAllowlistTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-25T12:00:00Z"), ZoneOffset.UTC);

    private static List<Violation> check(String groupId) {
        String pom = "<dependencies><dependency><groupId>" + groupId + "</groupId><artifactId>x</artifactId></dependency></dependencies>";
        GateContext context = new GateContext("run-1", NodeId.of("node"), new InMemoryArtifactStore(CLOCK),
                List.of(ProducedArtifact.of("shortener-service/pom.xml", pom)));
        return new DependencyAllowlistRule(SdlcWorkflows.ALLOWED_DEPENDENCY_GROUPS).evaluate(context);
    }

    @Test
    void testcontainersWasAddedForTheRealPostgreSqlTests() {
        assertThat(check("org.testcontainers")).isEmpty();
    }

    @Test
    void aGroupNobodyHasVettedIsStillBlocked() {
        assertThat(check("com.example.unvetted")).singleElement().satisfies(v -> assertThat(v.message()).contains("com.example.unvetted"));
    }
}
