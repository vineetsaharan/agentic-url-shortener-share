package io.github.vineetsaharan.api.store;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.vineetsaharan.api.support.PostgresDatabase;
import io.github.vineetsaharan.api.support.RequiresDocker;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The same journal tests on a real PostgreSQL, the production database. H2 in PostgreSQL mode accepts SQL that PostgreSQL does not
 * and the other way round, so this is what shows that the migrations and the journal's queries work on the real thing.
 */
@RequiresDocker
class JdbcRunJournalPostgresTest extends AbstractJdbcRunJournalTest {

    private DataSource dataSource;

    @Override
    DataSource emptyDatabase() {
        PostgresDatabase.Access database = PostgresDatabase.fresh();
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(database.url());
        config.setUsername(database.user());
        config.setPassword(database.password());
        config.setMaximumPoolSize(10);
        dataSource = new HikariDataSource(config);
        return dataSource;
    }

    /** Guards the guard: if this class were ever pointed at H2 by mistake, all of the above would pass and prove nothing. */
    @Test
    void thisReallyRanOnPostgreSQLAndBothMigrationsWereApplied() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        assertThat(jdbc.queryForObject("SELECT version()", String.class)).startsWith("PostgreSQL");
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class))
                .containsExactly("1", "2");
        assertThat(jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'runs_status_known'",
                String.class)).contains("ANY (ARRAY[");
    }
}
