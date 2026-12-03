package io.github.vineetsaharan.orchestrator.policy;

import io.github.vineetsaharan.orchestrator.artifact.InMemoryArtifactStore;
import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.GateResult;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.graph.NodeId;
import io.github.vineetsaharan.orchestrator.policy.rules.DependencyAllowlistRule;
import io.github.vineetsaharan.orchestrator.policy.rules.MaxChangeSizeRule;
import io.github.vineetsaharan.orchestrator.policy.rules.NoSecretsRule;
import io.github.vineetsaharan.orchestrator.policy.rules.PathContainmentRule;
import io.github.vineetsaharan.orchestrator.policy.rules.RequiredArtifactsRule;
import io.github.vineetsaharan.orchestrator.policy.rules.SensitiveAreaEscalationRule;
import io.github.vineetsaharan.orchestrator.policy.rules.SensitiveDataRule;
import io.github.vineetsaharan.orchestrator.policy.rules.UnsafeCodePatternsRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Secret-shaped test inputs are assembled from fragments at runtime so that no token-like literal appears in
 * the source tree, where repository secret scanning would (rightly) flag it.
 */
class PolicyRulesTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T12:00:00Z"), ZoneOffset.UTC);

    private final InMemoryArtifactStore store = new InMemoryArtifactStore(CLOCK);

    private GateContext ctx(ProducedArtifact... outputs) {
        return new GateContext("run-1", NodeId.of("node"), store, List.of(outputs));
    }

    private static ProducedArtifact art(String name, String content) {
        return ProducedArtifact.of(name, content);
    }

    // ------------------------------------------------------------ SEC-001 secrets

    @ParameterizedTest
    @ValueSource(strings = {
            "AKIA|IOSFODNN7EXAMPLE",
            "-----BEGIN |RSA PRIVATE KEY-----",
            "gh|p_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "sk|-aaaaaaaaaaaaaaaaaaaaaaaa",
            "eyJhbGciOiJIUzI1|.eyJzdWIiOiIxMjM0NTY3|.SflKxwRJSMeKKF2QT4fw"})
    void knownSecretFormatsAreCriticalAndTheValueIsNeverEchoed(String fragments) {
        String secret = fragments.replace("|", "");

        List<Violation> violations = new NoSecretsRule().evaluate(ctx(art("notes.md", "config: " + secret)));

        assertThat(violations).hasSize(1);
        assertThat(violations.get(0).severity()).isEqualTo(Severity.CRITICAL);
        assertThat(violations.get(0).message()).doesNotContain(secret).contains("value withheld");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "String password = \"correct-horse-battery\";",
            "password: hunter2hunter2hunter2",
            "api_key = 'abcdef0123456789'",
            "\"secret\": \"zzzzzzzzzzzzzzzz\""})
    void hardCodedCredentialAssignmentsAreFlagged(String line) {
        assertThat(new NoSecretsRule().evaluate(ctx(art("Config.java", line)))).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "password: ${DB_PASSWORD}",
            "String token = tokenService.issue(user);",
            "api_key = \"changeme-please-1234\"",
            "password: \"\"",
            "private final String passwordEncoder = null;",
            "The user sets a password during registration."})
    void placeholdersEnvironmentReferencesAndPlainCodeAreNotFlagged(String line) {
        assertThat(new NoSecretsRule().evaluate(ctx(art("Config.java", line)))).isEmpty();
    }

    // ------------------------------------------------------------ SEC-002 paths

    @Test
    void relativePathsInsideAllowedPrefixesPass() {
        PathContainmentRule rule = new PathContainmentRule(Set.of("shortener-service/", "docs/"));

        assertThat(rule.evaluate(ctx(art("shortener-service/src/Foo.java", "x"), art("docs/a.md", "x")))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../outside.txt", "src/../../etc/passwd", "/etc/passwd", "C:/Windows/x.dll", "C:\\Windows\\x.dll"})
    void workspaceEscapesAreCritical(String name) {
        List<Violation> violations = new PathContainmentRule(Set.of("src/")).evaluate(ctx(art(name, "x")));

        assertThat(violations).singleElement().extracting(Violation::severity).isEqualTo(Severity.CRITICAL);
    }

    @Test
    void pathOutsideAllowedLocationsIsBlockedButNamesWithoutSlashAreNotPaths() {
        PathContainmentRule rule = new PathContainmentRule(Set.of("src/"));

        assertThat(rule.evaluate(ctx(art("build/out.jar", "x")))).singleElement()
                .extracting(Violation::severity).isEqualTo(Severity.BLOCK);
        assertThat(rule.evaluate(ctx(art("design-doc", "x")))).isEmpty();
        assertThat(new PathContainmentRule(Set.of()).evaluate(ctx(art("anywhere/x.txt", "x")))).isEmpty();
    }

    // ------------------------------------------------------------ SEC-003 unsafe code

    @ParameterizedTest
    @ValueSource(strings = {
            "Runtime.getRuntime().exec(cmd);",
            "new ProcessBuilder(\"ls\").start();",
            "new ObjectInputStream(in).readObject();",
            "Class.forName(name);",
            "MessageDigest.getInstance(\"MD5\");",
            "MessageDigest.getInstance(\"SHA-1\");",
            "String q = \"SELECT * FROM urls WHERE code = '\" + code + \"'\";"})
    void unsafeJavaConstructsAreBlocked(String code) {
        List<Violation> violations = new UnsafeCodePatternsRule().evaluate(ctx(art("Foo.java", code)));

        assertThat(violations).hasSize(1);
        assertThat(violations.get(0).severity()).isEqualTo(Severity.BLOCK);
    }

    @Test
    void safeJavaAndNonJavaFilesPass() {
        UnsafeCodePatternsRule rule = new UnsafeCodePatternsRule();

        assertThat(rule.evaluate(ctx(art("Foo.java",
                "var ps = conn.prepareStatement(\"SELECT * FROM urls WHERE code = ?\");"
                        + "MessageDigest.getInstance(\"SHA-256\");")))).isEmpty();
        assertThat(rule.evaluate(ctx(art("notes.md", "Never call Runtime.getRuntime().exec here")))).isEmpty();
    }

    // ------------------------------------------------------------ SEC-004 dependencies

    @Test
    void dependenciesOutsideTheAllowlistAreBlocked() {
        String pom = "<dependencies>"
                + "<dependency><groupId>org.springframework.boot</groupId><artifactId>x</artifactId></dependency>"
                + "<dependency>\n  <groupId> com.shady.lib </groupId><artifactId>y</artifactId></dependency>"
                + "</dependencies>";
        DependencyAllowlistRule rule = new DependencyAllowlistRule(Set.of("org.springframework", "org.junit"));

        List<Violation> violations = rule.evaluate(ctx(art("shortener-service/pom.xml", pom), art("notes.md", pom)));

        assertThat(violations).singleElement().satisfies(v -> {
            assertThat(v.severity()).isEqualTo(Severity.BLOCK);
            assertThat(v.message()).contains("com.shady.lib");
        });
    }

    // ------------------------------------------------------------ CMP-001 sensitive data

    @Test
    void socialSecurityNumbersAndLuhnValidCardNumbersAreBlockedWithoutEchoingThem() {
        SensitiveDataRule rule = new SensitiveDataRule();

        List<Violation> ssn = rule.evaluate(ctx(art("fixtures.json", "{\"ssn\": \"123-45-6789\"}")));
        List<Violation> card = rule.evaluate(ctx(art("fixtures.json", "card 4111 1111 1111 1111 expires soon")));

        assertThat(ssn).hasSize(1);
        assertThat(card).hasSize(1);
        assertThat(ssn.get(0).message()).doesNotContain("123-45-6789");
        assertThat(card.get(0).message()).doesNotContain("4111");
        assertThat(card.get(0).severity()).isEqualTo(Severity.BLOCK);
    }

    @Test
    void identifiersThatMerelyPassTheChecksumAreNotCards() {
        SensitiveDataRule rule = new SensitiveDataRule();

        // Found by the brownfield run: an all-zero dummy UUID in a test passes the Luhn check but is plainly not a card.
        assertThat(rule.evaluate(ctx(art("T.java", "var id = \"00000000-0000-0000-0000-000000000000\";")))).isEmpty();
        assertThat(rule.evaluate(ctx(art("T.java", "var id = \"1234abcd-0000-0000-0000-000000000000\";")))).isEmpty();
        assertThat(rule.evaluate(ctx(art("a.txt", "0000 0000 0000 0000")))).as("one repeated digit").isEmpty();
        assertThat(rule.evaluate(ctx(art("a.txt", "1111111111111111")))).isEmpty();
        assertThat(rule.evaluate(ctx(art("a.txt", "card 4111 1111 1111 1111 and id 00000000-0000-0000-0000-000000000000")))).as("real cards are still found").hasSize(1);
    }

    @Test
    void ordinaryNumbersAreNotMistakenForCardsOrSsns() {
        SensitiveDataRule rule = new SensitiveDataRule();

        assertThat(rule.evaluate(ctx(art("a.txt", "order 1234 5678 9012 3456 shipped on 2026-10-24")))).isEmpty();
        assertThat(rule.evaluate(ctx(art("a.txt", "version 1.2.3 build 20261024")))).isEmpty();
    }

    // ------------------------------------------------------------ CMP-002 required artifacts

    @Test
    void requiredArtifactsMayComeFromTheStoreOrTheCurrentOutputs() {
        store.put("test-report", "ok", "agent", NodeId.of("test"), List.of(), "");
        RequiredArtifactsRule rule = new RequiredArtifactsRule(Set.of("test-report", "runbook", "architecture"));

        List<Violation> violations = rule.evaluate(ctx(art("runbook", "steps")));

        assertThat(violations).singleElement().satisfies(v -> {
            assertThat(v.message()).contains("'architecture'");
            assertThat(v.category()).isEqualTo(Category.COMPLIANCE);
        });
    }

    // ------------------------------------------------------------ CHG-001/002 change control

    @ParameterizedTest
    @ValueSource(strings = {
            "shortener-service/src/main/java/app/auth/JwtFilter.java",
            "shortener-service/src/main/java/app/security/Config.java",
            "shortener-service/src/main/resources/db/migration/V2__add_users.sql",
            "specs/shortener-api.yaml",
            ".github/workflows/ci.yml",
            "shortener-service/pom.xml",
            "CLAUDE.md"})
    void sensitiveAreasEscalateToHumanApproval(String name) {
        List<Violation> violations = new SensitiveAreaEscalationRule(SensitiveAreaEscalationRule.DEFAULT_MARKERS)
                .evaluate(ctx(art(name, "x")));

        assertThat(violations).singleElement().extracting(Violation::severity).isEqualTo(Severity.ESCALATE);
    }

    @Test
    void ordinaryFilesDoNotEscalate() {
        assertThat(new SensitiveAreaEscalationRule(SensitiveAreaEscalationRule.DEFAULT_MARKERS)
                .evaluate(ctx(art("shortener-service/src/main/java/app/url/UrlService.java", "x")))).isEmpty();
    }

    @Test
    void oversizedChangesAreBlocked() {
        MaxChangeSizeRule rule = new MaxChangeSizeRule(2, 10);

        assertThat(rule.evaluate(ctx(art("a", "x"), art("b", "x"), art("c", "x")))).hasSize(1);
        assertThat(rule.evaluate(ctx(art("a", "x".repeat(11))))).hasSize(1);
        assertThat(rule.evaluate(ctx(art("a", "x"), art("b", "x")))).isEmpty();
    }

    // ------------------------------------------------------------ engine behaviour

    @Test
    void gateStrictestSeverityWinsAndMapsToTheMatchingGateResult() {
        PolicyRule escalating = rule("T-ESC", Severity.ESCALATE);
        PolicyRule blocking = rule("T-BLK", Severity.BLOCK);
        PolicyRule critical = rule("T-CRIT", Severity.CRITICAL);
        PolicyRule silent = new PolicyRule() {
            public String id() { return "T-OK"; }
            public Category category() { return Category.SECURITY; }
            public List<Violation> evaluate(GateContext context) { return List.of(); }
        };

        GateResult none = new PolicyEngine(List.of(silent)).asGate("g").check(ctx());
        GateResult escalate = new PolicyEngine(List.of(silent, escalating)).asGate("g").check(ctx());
        GateResult block = new PolicyEngine(List.of(escalating, blocking)).asGate("g").check(ctx());
        GateResult crit = new PolicyEngine(List.of(blocking, critical, escalating)).asGate("g").check(ctx());

        assertThat(none).isEqualTo(GateResult.pass());
        assertThat(escalate.passed()).isTrue();
        assertThat(escalate.requiresApproval()).isTrue();
        assertThat(block.passed()).isFalse();
        assertThat(block.critical()).isFalse();
        assertThat(block.message()).contains("T-BLK").doesNotContain("T-ESC");
        assertThat(crit.passed()).isFalse();
        assertThat(crit.critical()).isTrue();
        assertThat(crit.message()).contains("T-CRIT");
    }

    @Test
    void standardPolicyPassesAnOrdinaryCleanChange() {
        PolicyEngine engine = PolicyEngine.standard(Set.of("shortener-service/"), Set.of("org.springframework"));

        PolicyReport report = engine.evaluate(ctx(
                art("shortener-service/src/main/java/app/url/UrlService.java", "class UrlService { }")));

        assertThat(report.clean()).isTrue();
        assertThat(report.summary()).isEmpty();
        assertThat(engine.rules()).hasSize(7);
    }

    private static PolicyRule rule(String id, Severity severity) {
        return new PolicyRule() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Category category() {
                return Category.SECURITY;
            }

            @Override
            public List<Violation> evaluate(GateContext context) {
                return List.of(new Violation(id, Category.SECURITY, severity, null, "finding from " + id));
            }
        };
    }
}
