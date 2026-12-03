package io.github.vineetsaharan.shortener;

import io.github.vineetsaharan.shortener.support.PostgresDatabase;
import io.github.vineetsaharan.shortener.support.RequiresDocker;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ShortenerApplicationTests}, unchanged, on a real PostgreSQL. Starting the context at all is the main check: Hibernate validates
 * every entity against the schema Flyway built there ({@code ddl-auto: validate}), which H2 in PostgreSQL mode can only approximate.
 */
@RequiresDocker
class ShortenerApplicationPostgresTest extends ShortenerApplicationTests {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.useFreshDatabase(registry);
    }

    @Autowired
    JdbcTemplate postgresJdbc;

    /**
     * Guards the guard: if this class were ever pointed at H2 by mistake, every test here would pass and prove nothing. It does not
     * count migrations, so that the same file serves the frozen v1 baseline, which has fewer of them than the live module.
     */
    @Test
    void thisReallyRanOnPostgreSQLAndTheMigrationsWereApplied() {
        assertThat(postgresJdbc.queryForObject("SELECT version()", String.class)).startsWith("PostgreSQL");
        assertThat(postgresJdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).startsWith("1");
    }
}
