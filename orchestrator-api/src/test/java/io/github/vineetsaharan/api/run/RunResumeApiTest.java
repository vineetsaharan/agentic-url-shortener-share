package io.github.vineetsaharan.api.run;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.api.config.ApiProperties;
import io.github.vineetsaharan.api.run.RunDtos.ApprovalView;
import io.github.vineetsaharan.api.run.RunDtos.RunDetail;
import io.github.vineetsaharan.api.run.RunDtos.RunSummary;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import io.github.vineetsaharan.orchestrator.persistence.RunJournal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Resuming through the API, and what a restarted service still knows. A "restart" is a second {@link RunService} built over
 * the same database and run folder, which is all a new process would have.
 */
@SpringBootTest(properties = {
        "orchestrator.reviewers.alice=alice-token-0123456789",
        "orchestrator.reviewers.bob=bob-token-0123456789abc",
        "orchestrator.approval-timeout=PT60S",
        "orchestrator.max-active-runs=3"})
@AutoConfigureMockMvc
class RunResumeApiTest {

    private static final String ALICE = "Bearer alice-token-0123456789";
    private static final String BOB = "Bearer bob-token-0123456789abc";
    private static final String RISK_ENGINE = "shortener-service/src/main/java/io/github/vineetsaharan/shortener/auth/RiskEngine.java";
    private static final Path RUNS = createRunsDirectory();

    @TestConfiguration
    static class FakeBuild {
        @Bean
        @Primary
        BuildRunners fakeBuilds() {
            return workspace -> path -> {
                int tests = Files.exists(path.resolve(RISK_ENGINE)) ? 165 : 134;
                return new BuildResult(true, 0, "[INFO] Tests run: " + tests + ", Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS",
                        Duration.ofSeconds(1));
            };
        }
    }

    @DynamicPropertySource
    static void locations(DynamicPropertyRegistry registry) {
        registry.add("orchestrator.repository", () -> repositoryRoot().toString());
        registry.add("orchestrator.runs-directory", RUNS::toString);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApiProperties properties;
    @Autowired
    BuildRunners buildRunners;
    @Autowired
    Clock clock;
    @Autowired
    Sleeper sleeper;
    @Autowired
    RunJournal journal;

    // ------------------------------------------------------------ resuming

    @Test
    void aSafeStoppedRunCanBeResumedAndFinishesUnderNamedApprovers() throws Exception {
        String runId = startAndStopAtFirstApproval("greenfield");

        MvcResult resumed = mvc.perform(authed(post("/api/runs/" + runId + "/resume"), BOB)).andExpect(status().isAccepted()).andReturn();
        assertThat(json.readTree(resumed.getResponse().getContentAsString()).get("state").asText()).isEqualTo("RUNNING");

        JsonNode finished = driveToTheEnd(runId, ALICE);

        assertThat(finished.get("state").asText()).isEqualTo("SUCCEEDED");
        assertThat(finished.get("auditChainValid").asBoolean()).isTrue();
        finished.get("nodes").forEach(n -> assertThat(n.get("state").asText()).isEqualTo("SUCCEEDED"));
        List<JsonNode> events = events(runId);
        assertThat(events.stream().filter(e -> e.get("type").asText().equals("RUN_STARTED"))).hasSize(1);
        assertThat(events).anySatisfy(e -> assertThat(e.get("type").asText()).isEqualTo("RUN_RESUMED"));
        assertThat(events).anySatisfy(e -> {
            assertThat(e.get("type").asText()).isEqualTo("RUN_RESUME_REQUESTED");
            assertThat(e.get("actor").asText()).as("who asked for the resume is on the record").isEqualTo("bob");
        });
    }

    @Test
    void onlyAnInterruptedOrStoppedRunCanBeResumedAndNeverTwice() throws Exception {
        mvc.perform(post("/api/runs/anything/resume")).andExpect(status().isUnauthorized());
        mvc.perform(authed(post("/api/runs/no-such-run/resume"), ALICE)).andExpect(status().isNotFound());
        mvc.perform(authed(post("/api/runs/..%2F..%2Fetc/resume"), ALICE)).andExpect(status().is4xxClientError());

        String live = start("brownfield");
        waitForApproval(live);
        mvc.perform(authed(post("/api/runs/" + live + "/resume"), ALICE)).andExpect(status().isConflict());
        stopAndWait(live);

        mvc.perform(authed(post("/api/runs/" + live + "/resume"), ALICE)).andExpect(status().isAccepted());
        mvc.perform(authed(post("/api/runs/" + live + "/resume"), BOB))
                .andExpect(status().isConflict());
        JsonNode done = driveToTheEnd(live, ALICE);
        assertThat(done.get("state").asText()).isEqualTo("SUCCEEDED");
        mvc.perform(authed(post("/api/runs/" + live + "/resume"), ALICE)).andExpect(status().isConflict());
    }

    @Test
    void aTamperedAuditLogRefusesTheResumeAndLeavesTheRunExactlyAsItWasUntilItIsRestored() throws Exception {
        String runId = startAndStopAtFirstApproval("greenfield");
        Path audit = RUNS.resolve(runId).resolve("audit.jsonl");
        String original = Files.readString(audit);
        Files.writeString(audit, original.replaceFirst("\"type\":\"RUN_STARTED\"", "\"type\":\"RUN_STARTEX\""));

        MvcResult refused = mvc.perform(authed(post("/api/runs/" + runId + "/resume"), ALICE)).andExpect(status().isConflict()).andReturn();

        assertThat(refused.getResponse().getContentAsString()).contains("audit log failed verification");
        JsonNode detail = detail(runId);
        assertThat(detail.get("state").asText()).isEqualTo("INTERRUPTED");
        assertThat(detail.get("reason").asText()).startsWith("resume refused");
        assertThat(detail.get("auditChainValid").asBoolean()).as("the damage is visible, not hidden").isFalse();
        assertThat(events(runId)).as("an edited log is not presented as history").isEmpty();

        Files.writeString(audit, original);
        mvc.perform(authed(post("/api/runs/" + runId + "/resume"), ALICE)).andExpect(status().isAccepted());
        assertThat(driveToTheEnd(runId, BOB).get("state").asText()).isEqualTo("SUCCEEDED");
    }

    // ------------------------------------------------------------ after a restart

    @Test
    void aRestartedServiceStillKnowsTheRunMarksItInterruptedAndCanResumeIt() throws Exception {
        String runId = startAndStopAtFirstApproval("brownfield");
        // The process died before it could write the final state: the journal still says the run is in progress.
        jdbc.update("UPDATE runs SET status = 'RUNNING', finished_at = NULL WHERE run_id = ?", runId);

        RunService restarted = new RunService(properties, buildRunners, clock, sleeper, journal);
        try {
            restarted.markRunsFromAPreviousProcessInterrupted();

            RunSummary listed = restarted.list().stream().filter(r -> r.id().equals(runId)).findFirst().orElseThrow();
            assertThat(listed.state()).isEqualTo("INTERRUPTED");

            RunDetail remembered = restarted.detail(runId);
            assertThat(remembered.nodes()).as("the whole plan, including steps never reached").hasSizeGreaterThan(5);
            assertThat(remembered.nodes()).as("what finished before the stop, and what the stop cancelled")
                    .extracting(RunDtos.NodeView::state).contains("SUCCEEDED", "CANCELLED");
            assertThat(remembered.auditChainValid()).isTrue();
            assertThat(restarted.events(runId, -1)).isNotEmpty();
            assertThat(restarted.metrics().runsStarted()).as("figures survive the restart").isPositive();

            RunSummary resumed = restarted.resume(runId, "bob");
            assertThat(resumed.state()).isEqualTo("RUNNING");

            RunDetail finished = driveToTheEnd(restarted, runId);
            assertThat(finished.state()).isEqualTo("SUCCEEDED");
            assertThat(finished.auditChainValid()).isTrue();
            assertThat(journal.find(runId).orElseThrow().resumeCount()).isEqualTo(1);
        } finally {
            restarted.shutdown();
        }
    }

    // ------------------------------------------------------------ helpers

    private String startAndStopAtFirstApproval(String scenario) throws Exception {
        String runId = start(scenario);
        waitForApproval(runId);
        mvc.perform(authed(post("/api/runs/" + runId + "/stop").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"simulated outage\"}"), BOB)).andExpect(status().isAccepted());
        JsonNode stopped = waitForFinish(runId);
        assertThat(stopped.get("state").asText()).isEqualTo("STOPPED");
        return runId;
    }

    private static MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", token);
    }

    private String start(String scenario) throws Exception {
        MvcResult result = mvc.perform(authed(post("/api/runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"scenario\":\"" + scenario + "\"}"), ALICE)).andExpect(status().isAccepted()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode detail(String runId) throws Exception {
        return json.readTree(mvc.perform(authed(get("/api/runs/" + runId), ALICE)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
    }

    private List<JsonNode> events(String runId) throws Exception {
        JsonNode array = json.readTree(mvc.perform(authed(get("/api/runs/" + runId + "/events").param("after", "-1"), ALICE))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<JsonNode> list = new ArrayList<>();
        array.forEach(list::add);
        return list;
    }

    private JsonNode waitForApproval(String runId) throws Exception {
        return poll(runId, d -> d.get("approvals").size() > 0 ? d.get("approvals").get(0) : null, "an approval request");
    }

    private JsonNode waitForFinish(String runId) throws Exception {
        return poll(runId, d -> d.get("finishedAt").isNull() ? null : d, "the run to finish");
    }

    private void stopAndWait(String runId) throws Exception {
        poll(runId, d -> d.get("finishedAt").isNull() && d.get("nodes").isEmpty() ? null : d, "the run to be stoppable");
        mvc.perform(authed(post("/api/runs/" + runId + "/stop"), ALICE));
        waitForFinish(runId);
    }

    private JsonNode poll(String runId, Function<JsonNode, JsonNode> probe, String what) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            JsonNode found = probe.apply(detail(runId));
            if (found != null) {
                return found;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for " + what + " in " + runId + "; state: " + detail(runId));
    }

    private JsonNode driveToTheEnd(String runId, String token) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < deadline) {
            JsonNode detail = detail(runId);
            if (!detail.get("finishedAt").isNull()) {
                return detail;
            }
            for (JsonNode approval : detail.get("approvals")) {
                mvc.perform(authed(post("/api/runs/" + runId + "/approvals/" + approval.get("nodeId").asText())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"approve\"}"), token));
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Run did not finish: " + detail(runId));
    }

    /** Same as above, but straight through a service instance instead of HTTP. */
    private RunDetail driveToTheEnd(RunService service, String runId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < deadline) {
            RunDetail detail = service.detail(runId);
            if (detail.finishedAt() != null) {
                return detail;
            }
            for (ApprovalView approval : detail.approvals()) {
                try {
                    service.decide(runId, approval.nodeId(), "approve", "", "bob");
                } catch (RuntimeException alreadyDecided) {
                    // decided between listing and deciding
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Run did not finish: " + service.detail(runId));
    }

    private static Path createRunsDirectory() {
        try {
            Path directory = Files.createTempDirectory("orchestrator-api-resume-runs");
            directory.toFile().deleteOnExit();
            return directory;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path repositoryRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("scenarios/baseline"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("Cannot find the repository root (scenarios/baseline)");
        }
        return dir;
    }
}
