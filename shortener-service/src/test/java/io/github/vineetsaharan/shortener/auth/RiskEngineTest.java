package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RiskEngineTest {

    private static final Instant NOW = Instant.parse("2026-10-24T12:00:00Z");

    private static ShortenerProperties properties(ShortenerProperties.Risk risk) {
        return new ShortenerProperties("http://short.test", new ShortenerProperties.Code(100),
                new ShortenerProperties.Auth("", Duration.ofMinutes(15), 5, Duration.ofMinutes(15), 4, risk,
                        new ShortenerProperties.Otp(Duration.ofMinutes(5), 3, 5, "")),
                new ShortenerProperties.Analytics(10),
                new ShortenerProperties.Cache(10, Duration.ofMinutes(1), Duration.ofSeconds(1)));
    }

    private final RiskEngine engine = new RiskEngine(properties(new ShortenerProperties.Risk(40, 30, 20, 10, 3, 40, 90)));

    private static User user(String lastCountry, int failures) {
        User user = new User("alice", "hash", NOW);
        user.recordLoginCountry(lastCountry);
        for (int i = 0; i < failures; i++) {
            user.recordFailure(NOW, 1000, Duration.ofMinutes(15));
        }
        return user;
    }

    private static LoginContext at(String device, String country) {
        return new LoginContext(device, country, NOW);
    }

    @Test
    void anAccountWithNoHistoryIsLowRisk() {
        RiskAssessment result = engine.assess(user(null, 0), false, false, at("device-aaaa", "DE"));

        assertThat(result.score()).isZero();
        assertThat(result.signals()).isEmpty();
        assertThat(result.decision()).isEqualTo(RiskDecision.ALLOW);
    }

    @Test
    void aFamiliarDeviceInTheUsualCountryIsLowRisk() {
        RiskAssessment result = engine.assess(user("DE", 0), true, true, at("device-aaaa", "DE"));

        assertThat(result.decision()).isEqualTo(RiskDecision.ALLOW);
        assertThat(result.score()).isZero();
    }

    @Test
    void anUnfamiliarDeviceOnAnAccountWithProvenDevicesAsksForASecondStep() {
        RiskAssessment result = engine.assess(user("DE", 0), true, false, at("device-bbbb", "DE"));

        assertThat(result.signals()).containsExactly(RiskSignal.NEW_DEVICE);
        assertThat(result.score()).isEqualTo(40);
        assertThat(result.decision()).isEqualTo(RiskDecision.STEP_UP);
    }

    @Test
    void aDeviceIsNotNewWhenTheAccountHasNoProvenDevicesToCompareWith() {
        assertThat(engine.assess(user("DE", 0), false, false, at("device-bbbb", "DE")).signals()).isEmpty();
    }

    @Test
    void aMissingDeviceIdIsASmallSignalNotAnAlarm() {
        RiskAssessment result = engine.assess(user("DE", 0), true, false, at(null, "DE"));

        assertThat(result.signals()).containsExactly(RiskSignal.NO_DEVICE_ID);
        assertThat(result.score()).isEqualTo(10);
        assertThat(result.decision()).isEqualTo(RiskDecision.ALLOW);
    }

    @Test
    void aNewCountryAloneIsNotEnoughToInterrupt() {
        RiskAssessment result = engine.assess(user("DE", 0), true, true, at("device-aaaa", "FR"));

        assertThat(result.signals()).containsExactly(RiskSignal.NEW_COUNTRY);
        assertThat(result.score()).isEqualTo(30);
        assertThat(result.decision()).isEqualTo(RiskDecision.ALLOW);
    }

    @Test
    void anUnknownCountryNeverCountsAsAChangeInEitherDirection() {
        assertThat(engine.assess(user("DE", 0), true, true, at("device-aaaa", "ZZ")).signals()).isEmpty();
        assertThat(engine.assess(user(null, 0), true, true, at("device-aaaa", "FR")).signals()).isEmpty();
        assertThat(engine.assess(user("DE", 0), true, true, at("device-aaaa", null)).signals()).isEmpty();
    }

    @Test
    void failuresCountOnlyAtTheThreshold() {
        assertThat(engine.assess(user("DE", 2), true, true, at("device-aaaa", "DE")).signals()).isEmpty();
        RiskAssessment atThreshold = engine.assess(user("DE", 3), true, true, at("device-aaaa", "DE"));
        assertThat(atThreshold.signals()).containsExactly(RiskSignal.RECENT_FAILURES);
        assertThat(atThreshold.score()).isEqualTo(20);
    }

    @Test
    void signalsAddUp() {
        RiskAssessment deviceAndCountry = engine.assess(user("DE", 0), true, false, at("device-bbbb", "FR"));
        RiskAssessment everything = engine.assess(user("DE", 3), true, false, at("device-bbbb", "FR"));

        assertThat(deviceAndCountry.score()).isEqualTo(70);
        assertThat(deviceAndCountry.decision()).isEqualTo(RiskDecision.STEP_UP);
        assertThat(everything.score()).isEqualTo(90);
        assertThat(everything.decision()).as("thresholds are inclusive").isEqualTo(RiskDecision.DENY);
        assertThat(everything.signals()).containsExactlyInAnyOrder(
                RiskSignal.NEW_DEVICE, RiskSignal.NEW_COUNTRY, RiskSignal.RECENT_FAILURES);
    }

    @Test
    void thePolicyIsDataSoChangingTheNumbersChangesTheDecisionWithoutChangingCode() {
        RiskEngine strict = new RiskEngine(properties(new ShortenerProperties.Risk(40, 30, 20, 10, 3, 30, 60)));
        RiskEngine lenient = new RiskEngine(properties(new ShortenerProperties.Risk(10, 10, 10, 10, 3, 40, 90)));

        assertThat(strict.assess(user("DE", 0), true, true, at("device-aaaa", "FR")).decision()).isEqualTo(RiskDecision.STEP_UP);
        assertThat(strict.assess(user("DE", 0), true, false, at("device-bbbb", "FR")).decision()).isEqualTo(RiskDecision.DENY);
        assertThat(lenient.assess(user("DE", 0), true, false, at("device-bbbb", "FR")).decision()).isEqualTo(RiskDecision.ALLOW);
    }

    @Test
    void theScoreNeverExceedsOneHundred() {
        RiskEngine heavy = new RiskEngine(properties(new ShortenerProperties.Risk(80, 80, 80, 80, 1, 40, 200)));

        RiskAssessment result = heavy.assess(user("DE", 5), true, false, at("device-bbbb", "FR"));

        assertThat(result.score()).isEqualTo(100);
        assertThat(result.decision()).isEqualTo(RiskDecision.STEP_UP);
    }

    @Test
    void hashingIsKeyedAndPurposeBound() {
        javax.crypto.spec.SecretKeySpec key = new javax.crypto.spec.SecretKeySpec(
                "a-key-that-is-long-enough-for-hmac-sha256".getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256");
        SecretHasher hasher = new SecretHasher(key);
        SecretHasher other = new SecretHasher(new javax.crypto.spec.SecretKeySpec(
                "a-different-key-that-is-also-long-enough".getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));

        assertThat(hasher.hash("device", "abc")).hasSize(64).isEqualTo(hasher.hash("device", "abc"))
                .isNotEqualTo(hasher.hash("device", "abd")).isNotEqualTo(hasher.hash("otp", "abc"))
                .isNotEqualTo(other.hash("device", "abc")).doesNotContain("abc");
    }
}
