package io.github.vineetsaharan.shortener.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * One PostgreSQL for the whole test run, started the first time a test asks for it and stopped with the JVM, handing every caller a
 * database of its own so that tests never see each other's rows.
 */
public final class PostgresDatabase {

    /**
     * PostgreSQL 17, pinned by digest the way the third-party actions are pinned by commit: a tag can be moved to different content, a
     * digest cannot. Update it deliberately, after reading the release notes.
     */
    private static final DockerImageName IMAGE = DockerImageName
            .parse("postgres@sha256:b8faeff7712663c2773a190181e1246e37e364b887611c04658c28b44e2408fe")
            .asCompatibleSubstituteFor("postgres");

    private static PostgreSQLContainer container;

    private PostgresDatabase() {
    }

    /** Points the application's datasource at a fresh, empty database in the shared PostgreSQL. */
    public static void useFreshDatabase(DynamicPropertyRegistry registry) {
        String url = createDatabase();
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> container.getUsername());
        registry.add("spring.datasource.password", () -> container.getPassword());
    }

    private static synchronized String createDatabase() {
        if (container == null) {
            container = new PostgreSQLContainer(IMAGE);
            container.start();
        }
        String name = "t_" + UUID.randomUUID().toString().replace('-', '_');
        try (Connection admin = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(), container.getPassword());
             Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create a test database in PostgreSQL", e);
        }
        return "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5432) + "/" + name;
    }
}
