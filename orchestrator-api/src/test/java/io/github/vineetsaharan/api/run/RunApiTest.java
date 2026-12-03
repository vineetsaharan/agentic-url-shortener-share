package io.github.vineetsaharan.api.run;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.workflow.AmbiguousReplay;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The API against the real engine and the recorded agents. Only the Maven build is replaced, as in the CLI tests; the
 * people are the test, calling the endpoints a dashboard would.
 */
@SpringBootTest(properties = {
        "orchestrator.reviewers.alice=alice-token-0123456789",
        "orchestrator.reviewers.bob=bob-token-0123456789abc",
        "orchestrator.approval-timeout=PT60S",
        "orchestrator.max-active-runs=2"})
@AutoConfigureMockMvc
class RunApiTest {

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

    // ------------------------------------------------------------ access

    @Test
    void everyEndpointRequiresAReviewerToken() throws Exception {
        mvc.perform(get("/api/runs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/runs").header("Authorization", "Bearer not-a-real-token-at-all"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/runs").header("Authorization", "Basic YWxpY2U6cGFzcw=="))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/runs").contentType(MediaType.APPLICATION_JSON).content("{\"scenario\":\"greenfield\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/metrics")).andExpect(status().isUnauthorized());
    }

    /** The router decodes an address before matching it, so the token check has to read it the same way. */
    @Test
    void spellingAnAddressDifferentlyDoesNotSkipTheTokenCheck() throws Exception {
        for (String spelling : List.of("/%61pi/runs", "/a%70i/metrics", "/api;x=1/runs", "/%61pi/runs/any-run",
                "/%61pi/runs/any-run/events", "/%61pi/runs/any-run/report")) {
            int answered = mvc.perform(get(URI.create(spelling))).andReturn().getResponse().getStatus();
            assertThat(answered).as(spelling).isEqualTo(401);
        }
    }

    @Test
    void rejectedCallsAnswerWithAProblemBodyThatRevealsNothing() throws Exception {
        MvcResult result = mvc.perform(get("/api/runs")).andExpect(status().isUnauthorized()).andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(body.get("status").asInt()).isEqualTo(401);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("alice");
    }

    // ------------------------------------------------------------ validation

    @Test
    void requestErrorsKeepTheirOwnStatusAsProblems() throws Exception {
        mvc.perform(authed(get("/api/nothing-here"), ALICE)).andExpect(status().isNotFound());
        mvc.perform(authed(post("/api/metrics"), ALICE)).andExpect(status().isMethodNotAllowed());
        mvc.perform(authed(get("/api/runs/x/events").param("after", "abc"), ALICE)).andExpect(status().isBadRequest());
        MvcResult result = mvc.perform(authed(post("/api/runs"), ALICE)).andReturn();
        assertThat(result.getResponse().getStatus()).isIn(400, 415);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
    }

    @Test
    void startingARunValidatesTheRequest() throws Exception {
        startRaw("{\"scenario\":\"nonsense\"}").andExpect(status().isBadRequest());
        startRaw("{}").andExpect(status().isBadRequest());
        startRaw("{\"scenario\":\"brownfield\",\"request\":\"do something\"}").andExpect(status().isBadRequest());
        startRaw("{\"scenario\":\"ambiguous\",\"request\":\"" + "x".repeat(501) + "\"}").andExpect(status().isBadRequest());
        startRaw("{\"scenario\":\"ambiguous\",\"request\":\"  \"}").andExpect(status().isBadRequest());
        startRaw("not json").andExpect(status().isBadRequest());
    }

    @Test
    void unknownRunsAreNotFoundAndNothingPendingIsAConflict() throws Exception {
        mvc.perform(authed(get("/api/runs/no-such-run"), ALICE)).andExpect(status().isNotFound());
        mvc.perform(authed(get("/api/runs/no-such-run/events"), ALICE)).andExpect(status().isNotFound());
        mvc.perform(authed(post("/api/runs/no-such-run/stop"), ALICE)).andExpect(status().isNotFound());

        String runId = start("brownfield", ALICE);
        waitForApproval(runId);
        mvc.perform(authed(post("/api/runs/" + runId + "/approvals/no-such-node").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"approve\"}"), ALICE)).andExpect(status().isNotFound());
        mvc.perform(authed(post("/api/runs/" + runId + "/questions/no-such-node").contentType(MediaType.APPLICATION_JSON)
                .content("{\"answers\":{\"a\":\"b\"}}"), ALICE)).andExpect(status().isNotFound());
        mvc.perform(authed(get("/api/runs/" + runId + "/report"), ALICE)).andExpect(status().isConflict());
        stopAndWait(runId);
    }

    // ------------------------------------------------------------ approvals

    @Test
    void aGreenfieldRunFinishesOnlyBecauseNamedPeopleApprovedIt() throws Exception {
        String runId = start("greenfield", ALICE);
        List<String> approvedBy = new ArrayList<>();
        JsonNode finalDetail = driveToTheEnd(runId, approvedBy, BOB);

        assertThat(finalDetail.get("state").asText()).isEqualTo("SUCCEEDED");
        assertThat(approvedBy).as("a human had to approve at least one step").isNotEmpty();
        assertThat(finalDetail.get("auditChainValid").asBoolean()).isTrue();
        assertThat(finalDetail.get("metrics").get("runsSucceeded").asInt()).isEqualTo(1);
        assertThat(finalDetail.get("nodes")).isNotEmpty();
        finalDetail.get("nodes").forEach(n -> assertThat(n.get("state").asText()).isEqualTo("SUCCEEDED"));

        List<JsonNode> events = events(runId, -1);
        assertThat(events.get(0).get("seq").asInt()).isZero();
        assertThat(events).anySatisfy(e -> {
            assertThat(e.get("type").asText()).isEqualTo("RUN_REQUESTED");
            assertThat(e.get("actor").asText()).isEqualTo("alice");
        });
        List<JsonNode> grants = events.stream().filter(e -> e.get("type").asText().equals("APPROVAL_GRANTED")).toList();
        assertThat(grants).hasSameSizeAs(approvedBy);
        assertThat(grants).allSatisfy(e -> assertThat(e.get("actor").asText()).isEqualTo("bob"));

        String report = mvc.perform(authed(get("/api/runs/" + runId + "/report"), ALICE)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(report).contains("# ").contains("bob");
    }

    @Test
    void theApproverIsTheAuthenticatedReviewerWhateverTheBodySays() throws Exception {
        String runId = start("brownfield", ALICE);
        JsonNode approval = waitForApproval(runId);
        String node = approval.get("nodeId").asText();

        mvc.perform(authed(post("/api/runs/" + runId + "/approvals/" + node).contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"approve\",\"comment\":\"fine\",\"approver\":\"mallory\",\"actor\":\"mallory\"}"), BOB))
                .andExpect(status().isNoContent());

        // The call returns once the decision is handed to the engine; the engine files it in the audit log a moment later.
        List<JsonNode> grants = waitForEvents(runId,
                e -> e.get("type").asText().equals("APPROVAL_GRANTED") && node.equals(e.path("nodeId").asText()));
        assertThat(grants).hasSize(1);
        assertThat(grants.get(0).get("actor").asText()).isEqualTo("bob");
        assertThat(events(runId, -1)).noneSatisfy(e -> assertThat(e.get("actor").asText()).isEqualTo("mallory"));
        stopAndWait(runId);
    }

    @Test
    void decidingTwiceOrWithAnUnknownDecisionIsRefused() throws Exception {
        String runId = start("brownfield", ALICE);
        String node = waitForApproval(runId).get("nodeId").asText();
        String url = "/api/runs/" + runId + "/approvals/" + node;

        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"maybe\"}"), ALICE))
                .andExpect(status().isBadRequest());
        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"approve\",\"comment\":\""
                + "c".repeat(1001) + "\"}"), ALICE)).andExpect(status().isBadRequest());
        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"approve\"}"), ALICE))
                .andExpect(status().isNoContent());
        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"approve\"}"), BOB))
                .andExpect(status().isConflict());
        stopAndWait(runId);
    }

    @Test
    void aRejectionIsRecordedAndTheRunDoesNotSucceed() throws Exception {
        String runId = start("brownfield", ALICE);

        // The engine retries a rejected step within its budget, which asks for approval again; keep refusing until it gives up.
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        int rejections = 0;
        while (System.nanoTime() < deadline && detail(runId).get("finishedAt").isNull()) {
            for (JsonNode approval : detail(runId).get("approvals")) {
                int code = mvc.perform(authed(post("/api/runs/" + runId + "/approvals/" + approval.get("nodeId").asText())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"reject\",\"comment\":\"not acceptable\"}"), BOB)).andReturn().getResponse().getStatus();
                if (code == 204) {
                    rejections++;
                }
            }
            Thread.sleep(25);
        }
        assertThat(rejections).isPositive();

        JsonNode detail = waitForFinish(runId);
        assertThat(detail.get("state").asText()).isNotEqualTo("SUCCEEDED");
        assertThat(events(runId, -1)).anySatisfy(e -> {
            assertThat(e.get("type").asText()).isEqualTo("APPROVAL_REJECTED");
            assertThat(e.get("actor").asText()).isEqualTo("bob");
        });
        assertThat(detail.get("auditChainValid").asBoolean()).isTrue();
    }

    // ------------------------------------------------------------ questions

    @Test
    void anAmbiguousRunAsksPeopleQuestionsAndTheirAnswersShapeThePlan() throws Exception {
        String runId = start("ambiguous", ALICE);
        JsonNode set = waitForQuestions(runId);
        String node = set.get("nodeId").asText();
        int nodesBefore = detail(runId).get("nodes").size();
        String url = "/api/runs/" + runId + "/questions/" + node;

        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"answers\":{}}"), BOB))
                .andExpect(status().isBadRequest());
        Map<String, String> wrong = new java.util.HashMap<>(AmbiguousReplay.DEMO_ANSWERS);
        wrong.put("friction", "this is not one of the options");
        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("answers", wrong))), BOB))
                .andExpect(status().isBadRequest());
        assertThat(detail(runId).get("questions")).as("a bad answer leaves the questions pending").hasSize(1);

        mvc.perform(authed(post(url).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("answers", AmbiguousReplay.DEMO_ANSWERS))), BOB)).andExpect(status().isNoContent());

        JsonNode finished = driveToTheEnd(runId, new ArrayList<>(), ALICE);
        assertThat(finished.get("state").asText()).isEqualTo("SUCCEEDED");
        assertThat(finished.get("nodes").size()).as("the plan grew after the answers").isGreaterThan(nodesBefore);
        assertThat(events(runId, -1)).anySatisfy(e -> {
            assertThat(e.get("type").asText()).isEqualTo("CLARIFICATION_ANSWERED");
            assertThat(e.get("actor").asText()).isEqualTo("bob");
        });
    }

    // ------------------------------------------------------------ control

    @Test
    void aRunCanBeSafeStoppedAndIsThenFinished() throws Exception {
        String runId = start("brownfield", ALICE);
        waitForApproval(runId);

        mvc.perform(authed(post("/api/runs/" + runId + "/stop").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"changed my mind\"}"), BOB)).andExpect(status().isAccepted());

        JsonNode detail = waitForFinish(runId);
        assertThat(detail.get("state").asText()).isEqualTo("STOPPED");
        assertThat(detail.get("approvals")).isEmpty();
        mvc.perform(authed(post("/api/runs/" + runId + "/stop"), ALICE)).andExpect(status().isConflict());
        mvc.perform(authed(post("/api/runs/" + runId + "/approvals/analyze-impact").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"approve\"}"), ALICE)).andExpect(status().isConflict());
        assertThat(events(runId, -1)).anySatisfy(e -> assertThat(e.get("actor").asText()).isEqualTo("bob"));
    }

    @Test
    void onlyAFewRunsMayBeActiveAtOnce() throws Exception {
        List<String> started = new ArrayList<>();
        try {
            started.add(start("brownfield", ALICE));
            started.add(start("brownfield", ALICE));
            MvcResult third = startRaw("{\"scenario\":\"brownfield\"}").andReturn();
            if (third.getResponse().getStatus() == 202) {
                started.add(json.readTree(third.getResponse().getContentAsString()).get("id").asText());
            }
            assertThat(third.getResponse().getStatus()).isEqualTo(429);
        } finally {
            for (String id : started) {
                stopAndWait(id);
            }
        }
    }

    @Test
    void eventsCanBeReadIncrementally() throws Exception {
        String runId = start("brownfield", ALICE);
        waitForApproval(runId);
        List<JsonNode> all = events(runId, -1);
        assertThat(all).isNotEmpty();
        long last = all.get(all.size() - 1).get("seq").asLong();
        assertThat(events(runId, last)).isEmpty();
        assertThat(events(runId, last - 1)).hasSize(1);
        for (int i = 0; i < all.size(); i++) {
            assertThat(all.get(i).get("seq").asInt()).isEqualTo(i);
        }
        stopAndWait(runId);
    }

    @Test
    void metricsCoverFinishedRuns() throws Exception {
        String runId = start("brownfield", ALICE);
        waitForApproval(runId);
        stopAndWait(runId);
        JsonNode metrics = json.readTree(mvc.perform(authed(get("/api/metrics"), ALICE)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
        assertThat(metrics.get("runsStarted").asInt()).isPositive();
        assertThat(metrics.has("successRate")).isTrue();
    }

    // ------------------------------------------------------------ helpers

    private static MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", token);
    }

    private org.springframework.test.web.servlet.ResultActions startRaw(String body) throws Exception {
        return mvc.perform(authed(post("/api/runs").contentType(MediaType.APPLICATION_JSON).content(body), ALICE));
    }

    private String start(String scenario, String token) throws Exception {
        MvcResult result = mvc.perform(authed(post("/api/runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"scenario\":\"" + scenario + "\"}"), token)).andExpect(status().isAccepted()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode detail(String runId) throws Exception {
        return json.readTree(mvc.perform(authed(get("/api/runs/" + runId), ALICE)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
    }

    private List<JsonNode> events(String runId, long after) throws Exception {
        JsonNode array = json.readTree(mvc.perform(authed(get("/api/runs/" + runId + "/events").param("after", String.valueOf(after)), ALICE))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<JsonNode> list = new ArrayList<>();
        array.forEach(list::add);
        return list;
    }

    /** The audit entries matching {@code wanted}, once there is at least one (or after ten seconds, whatever there is). */
    private List<JsonNode> waitForEvents(String runId, java.util.function.Predicate<JsonNode> wanted) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        List<JsonNode> matching = events(runId, -1).stream().filter(wanted).toList();
        while (matching.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(25);
            matching = events(runId, -1).stream().filter(wanted).toList();
        }
        return matching;
    }

    private JsonNode waitForApproval(String runId) throws Exception {
        return poll(runId, d -> d.get("approvals").size() > 0 ? d.get("approvals").get(0) : null, "an approval request");
    }

    private JsonNode waitForQuestions(String runId) throws Exception {
        return poll(runId, d -> d.get("questions").size() > 0 ? d.get("questions").get(0) : null, "questions");
    }

    private JsonNode waitForFinish(String runId) throws Exception {
        return poll(runId, d -> d.get("finishedAt").isNull() ? null : d, "the run to finish");
    }

    private void stopAndWait(String runId) throws Exception {
        // A run that is still being prepared cannot be stopped yet (409), so wait until it has a plan.
        poll(runId, d -> d.get("finishedAt").isNull() && d.get("nodes").isEmpty() ? null : d, "the run to be stoppable");
        if (detail(runId).get("finishedAt").isNull()) {
            mvc.perform(authed(post("/api/runs/" + runId + "/stop"), ALICE));
        }
        waitForFinish(runId);
    }

    private JsonNode poll(String runId, java.util.function.Function<JsonNode, JsonNode> probe, String what) throws Exception {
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

    /** Approves every request as the given reviewer until the run finishes; records which nodes were approved. */
    private JsonNode driveToTheEnd(String runId, List<String> approvedNodes, String reviewerToken) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < deadline) {
            JsonNode detail = detail(runId);
            if (!detail.get("finishedAt").isNull()) {
                return detail;
            }
            for (JsonNode approval : detail.get("approvals")) {
                String node = approval.get("nodeId").asText();
                int statusCode = mvc.perform(authed(post("/api/runs/" + runId + "/approvals/" + node)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"approve\"}"), reviewerToken))
                        .andReturn().getResponse().getStatus();
                if (statusCode == 204) {
                    approvedNodes.add(node);
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Run did not finish: " + detail(runId));
    }

    private static Path createRunsDirectory() {
        try {
            Path directory = Files.createTempDirectory("orchestrator-api-runs");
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
