package io.github.vineetsaharan.shortener;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class ShortenerApplicationTests {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void contextLoadsAndFlywayAppliedTheSchema() {
        Integer applied = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = TRUE", Integer.class);

        assertThat(applied).isGreaterThanOrEqualTo(1);
    }

    @Test
    void theCodeSequenceStepMatchesTheConfiguredBlockSize() {
        Long first = jdbc.queryForObject("SELECT nextval('short_code_seq')", Long.class);
        Long second = jdbc.queryForObject("SELECT nextval('short_code_seq')", Long.class);

        assertThat(second - first).isEqualTo(100L);
    }

    @Test
    void shortCodesAreUniqueAtTheDatabaseLevelToo() {
        jdbc.update("INSERT INTO short_urls (short_code, long_url, custom_alias, created_at) VALUES (?, ?, FALSE, CURRENT_TIMESTAMP)",
                "dupcheck1", "https://example.com/a");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                        "INSERT INTO short_urls (short_code, long_url, custom_alias, created_at) VALUES (?, ?, FALSE, CURRENT_TIMESTAMP)",
                        "dupcheck1", "https://example.com/b"))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }
}
