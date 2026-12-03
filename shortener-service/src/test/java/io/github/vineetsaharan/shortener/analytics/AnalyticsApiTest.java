package io.github.vineetsaharan.shortener.analytics;

import tools.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.shortener.support.MutableClock;
import io.github.vineetsaharan.shortener.support.TestClockConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static io.github.vineetsaharan.shortener.support.ApiTestSupport.createCode;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.login;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.registerAndLogin;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.uniqueName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestClockConfig.class)
class AnalyticsApiTest {

    private static final String TARGET = "https://www.example.com/landing";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    MutableClock clock;
    @Autowired
    ClickRecorder recorder;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    private void click(String code, String country, String referer) throws Exception {
        var request = get("/" + code);
        if (country != null) {
            request.header("X-Country-Code", country);
        }
        if (referer != null) {
            request.header("Referer", referer);
        }
        mvc.perform(request).andExpect(status().isFound());
    }

    private void settle() throws InterruptedException {
        assertThat(recorder.awaitIdle(Duration.ofSeconds(10))).as("click recorder drained").isTrue();
    }

    @Test
    void ownerSeesTotalsByCountryAndByDay() throws Exception {
        String username = uniqueName("alice");
        String token = registerAndLogin(mvc, mapper, username);
        String code = createCode(mvc, mapper, token, Map.of("long_url", TARGET));

        click(code, "DE", null);
        click(code, "DE", null);
        click(code, "us", null);
        click(code, "XYZ", null);
        click(code, null, null);
        clock.advance(Duration.ofDays(1));
        click(code, "DE", null);
        settle();
        token = login(mvc, mapper, username);

        mvc.perform(get("/urls/" + code + "/analytics").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.short_code").value(code))
                .andExpect(jsonPath("$.total_clicks").value(6))
                .andExpect(jsonPath("$.clicks_by_country.DE").value(3))
                .andExpect(jsonPath("$.clicks_by_country.US").value(1))
                .andExpect(jsonPath("$.clicks_by_country.ZZ").value(2))
                .andExpect(jsonPath("$.clicks_by_day['2026-10-24']").value(5))
                .andExpect(jsonPath("$.clicks_by_day['2026-10-25']").value(1));
    }

    @Test
    void clickCountAppearsInTheOwnersListing() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("bob"));
        String code = createCode(mvc, mapper, token, Map.of("long_url", TARGET));

        click(code, "FR", null);
        click(code, "FR", null);
        settle();

        mvc.perform(get("/urls").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].click_count").value(2));
    }

    @Test
    void aLinkWithNoClicksReportsZeroes() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("carol"));
        String code = createCode(mvc, mapper, token, Map.of("long_url", TARGET));

        mvc.perform(get("/urls/" + code + "/analytics").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_clicks").value(0))
                .andExpect(jsonPath("$.clicks_by_country").isEmpty())
                .andExpect(jsonPath("$.clicks_by_day").isEmpty());
    }

    @Test
    void onlyTheOwnerMayReadAnalytics() throws Exception {
        String owner = registerAndLogin(mvc, mapper, uniqueName("dave"));
        String other = registerAndLogin(mvc, mapper, uniqueName("erin"));
        String code = createCode(mvc, mapper, owner, Map.of("long_url", TARGET));
        String anonymousCode = createCode(mvc, mapper, null, Map.of("long_url", TARGET));

        mvc.perform(get("/urls/" + code + "/analytics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/urls/" + code + "/analytics").header("Authorization", "Bearer " + other))
                .andExpect(status().isForbidden());
        mvc.perform(get("/urls/" + anonymousCode + "/analytics").header("Authorization", "Bearer " + owner))
                .andExpect(status().isForbidden());
        mvc.perform(get("/urls/nosuchcode/analytics").header("Authorization", "Bearer " + owner))
                .andExpect(status().isNotFound());
    }

    @Test
    void missesAndExpiredLinksAreNotCounted() throws Exception {
        String username = uniqueName("frank");
        String token = registerAndLogin(mvc, mapper, username);
        String code = createCode(mvc, mapper, token,
                Map.of("long_url", TARGET, "expiration_date", "2026-10-24T12:30:00Z"));
        click(code, "DE", null);
        settle();

        clock.advance(Duration.ofHours(1));
        mvc.perform(get("/" + code)).andExpect(status().isGone());
        mvc.perform(get("/doesnotexist")).andExpect(status().isNotFound());
        settle();
        token = login(mvc, mapper, username);

        mvc.perform(get("/urls/" + code + "/analytics").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.total_clicks").value(1));
    }

    @Test
    void referrerIsReducedToItsHostAndNoPersonalDataColumnsExist() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("grace"));
        String code = createCode(mvc, mapper, token, Map.of("long_url", TARGET));

        click(code, "GB", "https://News.Example.org/story/42?utm=secret&user=someone");
        click(code, "GB", "not a url at all");
        settle();

        List<String> hosts = jdbc.queryForList(
                "SELECT referrer_host FROM click_events WHERE short_code = ? ORDER BY id", String.class, code);
        assertThat(hosts).containsExactly("news.example.org", null);

        List<String> columns = jdbc.queryForList(
                "SELECT LOWER(column_name) FROM information_schema.columns WHERE LOWER(table_name) = 'click_events'",
                String.class);
        assertThat(columns).containsExactlyInAnyOrder("id", "short_code", "clicked_at", "country", "referrer_host");
    }

    @Test
    void deletingALinkRemovesItsAnalyticsToo() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("heidi"));
        String code = createCode(mvc, mapper, token, Map.of("long_url", TARGET));
        click(code, "DE", null);
        settle();

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/urls/" + code)
                .header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM click_events WHERE short_code = ?", Long.class, code)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM click_counts WHERE short_code = ?", Long.class, code)).isZero();
    }
}
