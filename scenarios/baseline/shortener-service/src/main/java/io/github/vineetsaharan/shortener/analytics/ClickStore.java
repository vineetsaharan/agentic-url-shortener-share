package io.github.vineetsaharan.shortener.analytics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SQL for click counters and events. Plain SQL on purpose: the statements are few, must behave the same on
 * PostgreSQL and H2, and the counter update has to be a single atomic statement.
 */
@Repository
public class ClickStore {

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public ClickStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    /** Creates the counter row; called in the same transaction that creates the link. */
    public void initCounter(String shortCode) {
        jdbc.update("INSERT INTO click_counts (short_code, total) VALUES (?, 0)", shortCode);
    }

    /** Records one click: an event row and an atomic counter increment. Call inside a transaction. */
    public void record(ClickEvent event) {
        jdbc.update("INSERT INTO click_events (short_code, clicked_at, country, referrer_host) VALUES (?, ?, ?, ?)",
                event.shortCode(), Timestamp.from(event.clickedAt()), event.country(), event.referrerHost());
        jdbc.update("UPDATE click_counts SET total = total + 1 WHERE short_code = ?", event.shortCode());
    }

    public long total(String shortCode) {
        return jdbc.query("SELECT total FROM click_counts WHERE short_code = ?",
                rs -> rs.next() ? rs.getLong(1) : 0L, shortCode);
    }

    public Map<String, Long> totals(Collection<String> shortCodes) {
        if (shortCodes.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> result = new HashMap<>();
        named.query("SELECT short_code, total FROM click_counts WHERE short_code IN (:codes)",
                new MapSqlParameterSource("codes", shortCodes),
                rs -> {
                    result.put(rs.getString(1), rs.getLong(2));
                });
        return result;
    }

    public Map<String, Long> byCountry(String shortCode) {
        Map<String, Long> result = new LinkedHashMap<>();
        jdbc.query("SELECT country, COUNT(*) FROM click_events WHERE short_code = ? GROUP BY country ORDER BY COUNT(*) DESC, country",
                rs -> {
                    result.put(rs.getString(1), rs.getLong(2));
                }, shortCode);
        return result;
    }

    /** Clicks per UTC calendar day, oldest first. */
    public Map<String, Long> byDay(String shortCode) {
        Map<String, Long> result = new LinkedHashMap<>();
        // "day" is a reserved word in H2, so the query orders by the expression instead of an alias.
        String sql = """
                SELECT CAST(clicked_at AS DATE), COUNT(*) FROM click_events WHERE short_code = ?
                GROUP BY CAST(clicked_at AS DATE) ORDER BY CAST(clicked_at AS DATE)
                """;
        jdbc.query(sql,
                rs -> {
                    LocalDate day = rs.getDate(1).toLocalDate();
                    result.put(day.toString(), rs.getLong(2));
                }, shortCode);
        return result;
    }

    public void deleteAll(String shortCode) {
        jdbc.update("DELETE FROM click_events WHERE short_code = ?", shortCode);
        jdbc.update("DELETE FROM click_counts WHERE short_code = ?", shortCode);
    }
}
