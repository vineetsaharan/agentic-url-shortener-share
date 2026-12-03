package io.github.vineetsaharan.shortener.auth;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.shortener.support.CapturingChallengeSender;
import io.github.vineetsaharan.shortener.support.MutableClock;
import io.github.vineetsaharan.shortener.support.TestClockConfig;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.util.Map;

import static io.github.vineetsaharan.shortener.support.ApiTestSupport.STRONG_PASSWORD;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.json;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.uniqueName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestClockConfig.class)
class RiskBasedLoginApiTest {

    private static final String DEVICE_A = "device-aaaa1111";
    private static final String DEVICE_B = "device-bbbb2222";
    private static final String DEVICE_C = "device-cccc3333";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    MutableClock clock;
    @Autowired
    CapturingChallengeSender inbox;
    @Autowired
    JwtDecoder jwtDecoder;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    // ------------------------------------------------------------ helpers

    private String register() throws Exception {
        String username = uniqueName("rbl");
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json(mapper, Map.of("username", username, "password", STRONG_PASSWORD)))).andReturn();
        return username;
    }

    private MvcResult login(String username, String password, String device, String country) throws Exception {
        MockHttpServletRequestBuilder request = post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(mapper, Map.of("username", username, "password", password)));
        if (device != null) {
            request.header("X-Device-Id", device);
        }
        if (country != null) {
            request.header("X-Country-Code", country);
        }
        return mvc.perform(request).andReturn();
    }

    private MvcResult login(String username, String device, String country) throws Exception {
        return login(username, STRONG_PASSWORD, device, country);
    }

    private MvcResult verify(String challengeId, String code, String device) throws Exception {
        MockHttpServletRequestBuilder request = post("/auth/login/verify").contentType(MediaType.APPLICATION_JSON)
                .content(json(mapper, Map.of("challenge_id", challengeId, "code", code)));
        if (device != null) {
            request.header("X-Device-Id", device);
        }
        return mvc.perform(request).andReturn();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    /** Registers a user who has signed in once from device A in Germany, so there is history to compare against. */
    private String userWithHistory() throws Exception {
        String username = register();
        assertThat(status(login(username, DEVICE_A, "DE"))).isEqualTo(200);
        return username;
    }

    /** Starts a step-up from a new device and returns the challenge id. */
    private String challengeFrom(String username, String device, String country) throws Exception {
        MvcResult result = login(username, device, country);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(202);
        return body(result).get("challenge_id").asText();
    }

    private java.util.List<String> amr(MvcResult tokenResponse) throws Exception {
        return jwtDecoder.decode(body(tokenResponse).get("access_token").asText()).getClaimAsStringList("amr");
    }

    // ------------------------------------------------------------ low risk

    @Test
    void theFirstSignInHasNoHistoryToCompareWithSoItIsAllowedAndTheDeviceBecomesFamiliar() throws Exception {
        String username = register();

        MvcResult first = login(username, DEVICE_A, "DE");

        assertThat(status(first)).isEqualTo(200);
        assertThat(amr(first)).containsExactly("pwd");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trusted_devices td JOIN users u ON u.id = td.user_id WHERE u.username = ?",
                Integer.class, username)).isEqualTo(1);
        assertThat(inbox.sentCount(username)).isZero();
    }

    @Test
    void aFamiliarDeviceInTheUsualCountryStaysFrictionless() throws Exception {
        String username = userWithHistory();

        MvcResult again = login(username, DEVICE_A, "DE");

        assertThat(status(again)).isEqualTo(200);
        assertThat(amr(again)).containsExactly("pwd");
        assertThat(inbox.sentCount(username)).isZero();
    }

    @Test
    void aMissingDeviceIdAloneDoesNotInterrupt() throws Exception {
        String username = userWithHistory();

        assertThat(status(login(username, null, "DE"))).isEqualTo(200);
        assertThat(status(login(username, "short", "DE"))).as("a malformed id counts as absent").isEqualTo(200);
    }

    @Test
    void aNewCountryAloneDoesNotInterruptButIsRememberedSoItIsNotNewNextTime() throws Exception {
        String username = userWithHistory();

        assertThat(status(login(username, DEVICE_A, "FR"))).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT last_login_country FROM users WHERE username = ?", String.class, username)).isEqualTo("FR");
    }

    // ------------------------------------------------------------ step-up

    @Test
    void aNewDeviceGetsAChallengeAndNoToken() throws Exception {
        String username = userWithHistory();

        MvcResult result = login(username, DEVICE_B, "DE");
        String code = inbox.lastCodeFor(username);

        assertThat(status(result)).isEqualTo(202);
        JsonNode body = body(result);
        assertThat(body.get("method").asText()).isEqualTo("otp");
        assertThat(body.get("expires_in").asLong()).isEqualTo(300);
        assertThat(body.get("challenge_id").asText()).isNotBlank();
        assertThat(body.has("access_token")).isFalse();
        assertThat(code).matches("[0-9]{6}");
        assertThat(result.getResponse().getContentAsString()).doesNotContain(code);
    }

    @Test
    void theCorrectCodeCompletesTheSignInRecordsBothFactorsAndMakesTheDeviceFamiliar() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");

        MvcResult done = verify(challenge, inbox.lastCodeFor(username), DEVICE_B);

        assertThat(status(done)).isEqualTo(200);
        assertThat(amr(done)).containsExactly("pwd", "otp");
        assertThat(status(login(username, DEVICE_B, "DE"))).as("device B is now familiar").isEqualTo(200);
        String token = body(done).get("access_token").asText();
        mvc.perform(get("/urls").header("Authorization", "Bearer " + token)).andReturn();
    }

    @Test
    void aWrongCodeIsRefusedButTheChallengeSurvivesForAnotherTry() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");
        String right = inbox.lastCodeFor(username);
        String wrong = right.equals("000000") ? "111111" : "000000";

        assertThat(status(verify(challenge, wrong, DEVICE_B))).isEqualTo(401);
        assertThat(status(verify(challenge, right, DEVICE_B))).isEqualTo(200);
    }

    @Test
    void afterThreeWrongCodesTheChallengeIsDeadEvenForTheRightCode() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");
        String right = inbox.lastCodeFor(username);
        String wrong = right.equals("000000") ? "111111" : "000000";

        for (int i = 0; i < 3; i++) {
            assertThat(status(verify(challenge, wrong, DEVICE_B))).isEqualTo(401);
        }
        MvcResult fourth = verify(challenge, right, DEVICE_B);

        assertThat(status(fourth)).isEqualTo(429);
        assertThat(status(verify(challenge, right, DEVICE_B))).as("and it stays dead").isEqualTo(401);
    }

    @Test
    void aCodeWorksOnlyOnce() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");
        String code = inbox.lastCodeFor(username);

        assertThat(status(verify(challenge, code, DEVICE_B))).isEqualTo(200);
        assertThat(status(verify(challenge, code, DEVICE_B))).isEqualTo(401);
    }

    @Test
    void aCodeExpiresAfterFiveMinutes() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");
        String code = inbox.lastCodeFor(username);

        clock.advance(Duration.ofMinutes(5).plusSeconds(1));

        assertThat(status(verify(challenge, code, DEVICE_B))).isEqualTo(401);
    }

    @Test
    void aCodeInterceptedAndUsedFromAnotherDeviceIsUseless() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");
        String code = inbox.lastCodeFor(username);

        assertThat(status(verify(challenge, code, DEVICE_C))).isEqualTo(401);
        assertThat(status(verify(challenge, code, null))).isEqualTo(401);
        assertThat(status(verify(challenge, code, DEVICE_B))).as("the rightful device still can").isEqualTo(200);
    }

    @Test
    void everyFailureLooksTheSoACallerLearnsNothing() throws Exception {
        String username = userWithHistory();
        String challenge = challengeFrom(username, DEVICE_B, "DE");
        String right = inbox.lastCodeFor(username);
        String wrong = right.equals("000000") ? "111111" : "000000";

        JsonNode wrongCode = body(verify(challenge, wrong, DEVICE_B));
        JsonNode unknownChallenge = body(verify("00000000-0000-0000-0000-000000000000", right, DEVICE_B));
        JsonNode wrongDevice = body(verify(challenge, right, DEVICE_C));

        assertThat(wrongCode.get("detail")).isEqualTo(unknownChallenge.get("detail")).isEqualTo(wrongDevice.get("detail"));
        assertThat(wrongCode.get("title")).isEqualTo(unknownChallenge.get("title")).isEqualTo(wrongDevice.get("title"));
    }

    @Test
    void aNewerChallengeRetiresTheOlderOne() throws Exception {
        String username = userWithHistory();
        String first = challengeFrom(username, DEVICE_B, "DE");
        String firstCode = inbox.lastCodeFor(username);
        String second = challengeFrom(username, DEVICE_B, "DE");
        String secondCode = inbox.lastCodeFor(username);

        assertThat(status(verify(first, firstCode, DEVICE_B))).isEqualTo(401);
        assertThat(status(verify(second, secondCode, DEVICE_B))).isEqualTo(200);
    }

    @Test
    void theChannelCannotBeFloodedWithCodes() throws Exception {
        String username = userWithHistory();

        for (int i = 1; i <= 5; i++) {
            challengeFrom(username, "device-flood" + i + "xx", "DE");
        }
        MvcResult sixth = login(username, "device-flood6xxx", "DE");

        assertThat(status(sixth)).isEqualTo(429);
        assertThat(sixth.getResponse().getHeader("Retry-After")).isEqualTo("600");
        assertThat(inbox.sentCount(username)).isEqualTo(5);

        clock.advance(Duration.ofMinutes(11));
        assertThat(status(login(username, "device-flood6xxx", "DE"))).as("the window moves on").isEqualTo(202);
    }

    @Test
    void aNewCountryPlusRecentFailuresAlsoAsksForASecondStep() throws Exception {
        String username = userWithHistory();
        for (int i = 0; i < 3; i++) {
            assertThat(status(login(username, "not the password " + i, DEVICE_A, "DE"))).isEqualTo(401);
        }

        MvcResult result = login(username, DEVICE_A, "FR");

        assertThat(status(result)).isEqualTo(202);
    }

    // ------------------------------------------------------------ deny

    @Test
    void severalStrongSignalsTogetherAreRefusedEvenWithTheRightPassword() throws Exception {
        String username = userWithHistory();
        for (int i = 0; i < 3; i++) {
            login(username, "not the password " + i, DEVICE_B, "FR");
        }
        int sentBefore = inbox.sentCount(username);

        MvcResult result = login(username, DEVICE_B, "FR");

        assertThat(status(result)).isEqualTo(403);
        assertThat(result.getResponse().getContentType()).contains("application/problem+json");
        assertThat(body(result).get("title").asText()).isEqualTo("Sign-in blocked");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("access_token");
        assertThat(inbox.sentCount(username)).as("no code is sent to a blocked attempt").isEqualTo(sentBefore);
        assertThat(status(login(username, DEVICE_A, "DE"))).as("the owner's usual device still works").isEqualTo(200);
    }

    // ------------------------------------------------------------ storage and observability

    @Test
    void neitherTheCodeNorTheDeviceIdentifierIsStoredInTheClear() throws Exception {
        String username = userWithHistory();
        challengeFrom(username, DEVICE_B, "DE");
        String code = inbox.lastCodeFor(username);

        Map<String, Object> challenge = jdbc.queryForMap(
                "SELECT c.code_hash, c.device_hash FROM login_challenges c JOIN users u ON u.id = c.user_id WHERE u.username = ?", username);
        java.util.List<String> deviceHashes = jdbc.queryForList(
                "SELECT td.device_hash FROM trusted_devices td JOIN users u ON u.id = td.user_id WHERE u.username = ?", String.class, username);

        assertThat((String) challenge.get("code_hash")).hasSize(64).doesNotContain(code);
        assertThat((String) challenge.get("device_hash")).hasSize(64).doesNotContain(DEVICE_B);
        assertThat(deviceHashes).allSatisfy(hash -> assertThat(hash).hasSize(64).doesNotContain(DEVICE_A));
    }

    @Test
    void everyDecisionIsCountedByOutcome() throws Exception {
        String username = userWithHistory();
        double stepUpsBefore = meters.counter("shortener.auth.risk.decisions", "decision", "STEP_UP").count();
        double allowsBefore = meters.counter("shortener.auth.risk.decisions", "decision", "ALLOW").count();

        login(username, DEVICE_B, "DE");
        login(username, DEVICE_A, "DE");

        assertThat(meters.counter("shortener.auth.risk.decisions", "decision", "STEP_UP").count()).isEqualTo(stepUpsBefore + 1);
        assertThat(meters.counter("shortener.auth.risk.decisions", "decision", "ALLOW").count()).isEqualTo(allowsBefore + 1);
    }

    @Test
    void passwordFailureAndLockoutBehaveAsBefore() throws Exception {
        String username = register();

        assertThat(status(login(username, "wrong password here", DEVICE_A, "DE"))).isEqualTo(401);
        assertThat(status(login(uniqueName("nobody"), DEVICE_A, "DE"))).isEqualTo(401);
        for (int i = 0; i < 4; i++) {
            login(username, "wrong password here", DEVICE_A, "DE");
        }
        assertThat(status(login(username, DEVICE_A, "DE"))).as("locked after five failures").isEqualTo(429);
    }
}
