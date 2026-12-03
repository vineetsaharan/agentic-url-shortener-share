package io.github.vineetsaharan.agents.analysis;

import io.github.vineetsaharan.agents.analysis.CodebaseModel.ClassInfo;
import io.github.vineetsaharan.agents.workflow.RepositoryLocator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The analyzer is checked against the real code: the frozen v1 baseline and the live v2 tree. */
class CodebaseAnalyzerTest {

    private static final String BASE = "io.github.vineetsaharan.shortener.";

    private static CodebaseModel v1;
    private static CodebaseModel v2;

    @BeforeAll
    static void parse() {
        Path repo = RepositoryLocator.root();
        CodebaseAnalyzer analyzer = new CodebaseAnalyzer();
        v1 = analyzer.analyze(repo.resolve("scenarios/baseline"));
        v2 = analyzer.analyze(repo);
    }

    private static ClassInfo cls(CodebaseModel model, String simple) {
        return model.classes().stream().filter(c -> c.simpleName().equals(simple)).findFirst()
                .orElseThrow(() -> new AssertionError("no class " + simple));
    }

    @Test
    void separatesMainFromTestTypesAndKnowsTheFeaturePackages() {
        assertThat(v1.mainClasses()).isNotEmpty().noneMatch(ClassInfo::test);
        assertThat(v1.testClasses()).isNotEmpty().allMatch(ClassInfo::test);
        assertThat(v1.mainPackages()).containsExactlyInAnyOrder(
                "io.github.vineetsaharan.shortener", BASE + "analytics", BASE + "auth", BASE + "common", BASE + "url");
        assertThat(cls(v1, "AuthApiTest").test()).isTrue();
        assertThat(cls(v1, "AuthService").test()).isFalse();
    }

    @Test
    void findsDependenciesFromImportsAndSamePackageReferencesAndIgnoresLibraries() {
        assertThat(cls(v1, "AuthService").dependsOn()).contains(
                BASE + "auth.UserRepository", BASE + "auth.User", BASE + "auth.TokenService", BASE + "auth.PasswordPolicy",
                BASE + "common.ApiException", BASE + "common.ShortenerProperties");
        assertThat(cls(v1, "UrlController").dependsOn()).contains(BASE + "auth.CurrentUser", BASE + "url.UrlService");
        assertThat(cls(v1, "AuthController").dependsOn()).contains(BASE + "auth.AuthService");
        assertThat(cls(v1, "AuthService").dependsOn()).noneMatch(fqn -> !fqn.startsWith("io.github.vineetsaharan"));
    }

    @Test
    void followsNestedTypesAndStaticImportsToTheirOwners() {
        assertThat(cls(v1, "UrlController").dependsOn()).contains(BASE + "url.UrlDtos");
        assertThat(cls(v1, "UrlApiTest").dependsOn()).contains(BASE + "support.ApiTestSupport");
    }

    @Test
    void doesNotInventDependenciesBetweenUnrelatedFeatures() {
        assertThat(cls(v1, "AuthService").dependsOn()).noneMatch(fqn -> fqn.contains(".url.") || fqn.contains(".analytics."));
        assertThat(cls(v1, "UrlResolver").dependsOn()).noneMatch(fqn -> fqn.contains(".auth."));
    }

    @Test
    void readsHttpEndpointsWithTheirClassLevelPrefix() {
        assertThat(cls(v1, "AuthController").endpoints()).extracting(CodebaseModel.EndpointInfo::toString).containsExactlyInAnyOrder(
                "POST /auth/register -> AuthController#register", "POST /auth/login -> AuthController#login");
        assertThat(cls(v1, "UrlController").endpoints()).extracting(e -> e.httpMethod() + " " + e.path()).containsExactlyInAnyOrder(
                "POST /urls", "GET /urls", "DELETE /urls/{shortCode}");
        assertThat(cls(v1, "AnalyticsController").endpoints()).extracting(CodebaseModel.EndpointInfo::path)
                .containsExactly("/urls/{shortCode}/analytics");
        assertThat(cls(v1, "RedirectController").endpoints()).singleElement()
                .satisfies(e -> assertThat(e.httpMethod()).isEqualTo("GET"));
        assertThat(cls(v1, "UrlService").endpoints()).isEmpty();
    }

    @Test
    void readsEntitiesAndTheTablesTheyMapTo() {
        assertThat(cls(v1, "User").tableName()).isEqualTo("users");
        assertThat(cls(v1, "ShortUrl").tableName()).isEqualTo("short_urls");
        assertThat(cls(v1, "User").isEntity()).isTrue();
        assertThat(cls(v1, "UrlService").isEntity()).isFalse();
        assertThat(cls(v1, "ShortenerProperties").isConfigurationProperties()).isTrue();
    }

    @Test
    void readsTablesFromTheMigrationsAndWhichMigrationShapedThem() {
        assertThat(v1.tables()).extracting(CodebaseModel.TableInfo::name)
                .containsExactlyInAnyOrder("users", "short_urls", "click_counts", "click_events");
        assertThat(v1.tables().stream().filter(t -> t.name().equals("users")).findFirst().orElseThrow().createdBy())
                .containsExactly("V1__initial_schema.sql");

        assertThat(v2.tables()).extracting(CodebaseModel.TableInfo::name).contains("trusted_devices", "login_challenges");
        var users = v2.tables().stream().filter(t -> t.name().equals("users")).findFirst().orElseThrow();
        assertThat(users.alteredBy()).containsExactly("V2__risk_based_login.sql");
    }

    @Test
    void answersWhoDependsOnWhat() {
        String authService = BASE + "auth.AuthService";

        assertThat(v1.dependentsOf(authService)).contains(BASE + "auth.AuthController");
        assertThat(v1.transitiveDependentsOf(java.util.List.of(authService))).contains(BASE + "auth.AuthController")
                .doesNotContain(authService);
        assertThat(v1.dependentsOf(BASE + "auth.CurrentUser")).contains(BASE + "url.UrlController", BASE + "analytics.AnalyticsController");
    }

    @Test
    void recordsStringLiteralsSoCodeThatCallsAnEndpointByPathCanBeFound() {
        assertThat(cls(v1, "ApiTestSupport").stringLiterals()).contains("/auth/login", "/auth/register");
        assertThat(cls(v1, "AuthService").stringLiterals()).doesNotContain("/auth/login");
    }

    @Test
    void theLiveTreeShowsTheNewFeatureTheBaselineLacks() {
        assertThat(v1.classes()).noneMatch(c -> c.simpleName().equals("RiskEngine"));
        assertThat(v2.classes()).anyMatch(c -> c.simpleName().equals("RiskEngine"));
        assertThat(cls(v2, "AuthController").endpoints()).extracting(CodebaseModel.EndpointInfo::path).contains("/auth/login/verify");
        assertThat(v2.classes().size()).isGreaterThan(v1.classes().size());
    }

    @Test
    void aFileThatDoesNotParseIsAnErrorNotASilentGap(@TempDir Path dir) throws IOException {
        Path source = dir.resolve("shortener-service/src/main/java/demo");
        Files.createDirectories(source);
        Files.writeString(source.resolve("Broken.java"), "package demo; public class Broken { void x( }");

        assertThatThrownBy(() -> new CodebaseAnalyzer().analyze(dir))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Could not parse 1 file").hasMessageContaining("Broken.java");
    }

    @Test
    void aFolderWithoutTheModuleIsRejected(@TempDir Path dir) {
        assertThatThrownBy(() -> new CodebaseAnalyzer().analyze(dir)).isInstanceOf(IllegalArgumentException.class);
    }
}
