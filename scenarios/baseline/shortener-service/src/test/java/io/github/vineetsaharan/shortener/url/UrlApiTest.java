package io.github.vineetsaharan.shortener.url;

import tools.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.shortener.support.MutableClock;
import io.github.vineetsaharan.shortener.support.TestClockConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static io.github.vineetsaharan.shortener.support.ApiTestSupport.createCode;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.createLink;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.json;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.registerAndLogin;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.uniqueName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestClockConfig.class)
class UrlApiTest {

    private static final String LONG_URL = "https://www.example.com/some/very/long/url?with=query&and=more";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    MutableClock clock;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    // ------------------------------------------------------------ create and redirect

    @Test
    void anonymousCallerShortensAUrlAndTheCodeRedirectsToTheOriginal() throws Exception {
        var result = mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", LONG_URL))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.short_url", startsWith("http://short.test/")))
                .andExpect(header().string("Location", startsWith("http://short.test/")))
                .andReturn();
        String shortUrl = mapper.readTree(result.getResponse().getContentAsString()).get("short_url").asText();
        String code = shortUrl.substring(shortUrl.lastIndexOf('/') + 1);

        assertThat(code).matches("[0-9A-Za-z]{7}");
        mvc.perform(get("/" + code))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", LONG_URL))
                .andExpect(header().string("Cache-Control", "private, no-cache"));
    }

    @Test
    void generatedCodesAreAllDifferent() throws Exception {
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < 250; i++) {
            codes.add(createCode(mvc, mapper, null, Map.of("long_url", "https://example.com/page/" + i)));
        }

        assertThat(codes).hasSize(250);
    }

    @Test
    void sameLongUrlShortenedTwiceGetsTwoIndependentCodes() throws Exception {
        String first = createCode(mvc, mapper, null, Map.of("long_url", LONG_URL));
        String second = createCode(mvc, mapper, null, Map.of("long_url", LONG_URL));

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void customAliasBecomesTheShortCode() throws Exception {
        String alias = uniqueName("promo");

        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", LONG_URL, "custom_alias", alias))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.short_url").value("http://short.test/" + alias));

        mvc.perform(get("/" + alias)).andExpect(status().isFound()).andExpect(header().string("Location", LONG_URL));
    }

    @Test
    void aliasesAreCaseSensitive() throws Exception {
        String alias = uniqueName("Case");

        createCode(mvc, mapper, null, Map.of("long_url", LONG_URL, "custom_alias", alias));
        createCode(mvc, mapper, null, Map.of("long_url", "https://example.org/", "custom_alias", alias.toLowerCase()));

        mvc.perform(get("/" + alias)).andExpect(header().string("Location", LONG_URL));
        mvc.perform(get("/" + alias.toLowerCase())).andExpect(header().string("Location", "https://example.org/"));
    }

    @Test
    void takenAliasIsRejectedWith409AndTheOriginalLinkIsUntouched() throws Exception {
        String alias = uniqueName("taken");
        createCode(mvc, mapper, null, Map.of("long_url", LONG_URL, "custom_alias", alias));

        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", "https://evil.example/", "custom_alias", alias))))
                .andExpect(status().isConflict())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.correlation_id").exists());

        mvc.perform(get("/" + alias)).andExpect(header().string("Location", LONG_URL));
    }

    @Test
    void aGeneratedCodeNeverOverwritesAnExistingAlias() throws Exception {
        String generated = createCode(mvc, mapper, null, Map.of("long_url", LONG_URL));

        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", "https://other.example/", "custom_alias", generated))))
                .andExpect(status().isConflict());
        mvc.perform(get("/" + generated)).andExpect(header().string("Location", LONG_URL));
    }

    // ------------------------------------------------------------ validation

    @Test
    void invalidAliasesAreRejected() throws Exception {
        for (String alias : new String[] {"ab", "has space", "semi;colon", "urls", "Auth", "a".repeat(31)}) {
            mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                            .content(json(mapper, Map.of("long_url", LONG_URL, "custom_alias", alias))))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("Content-Type", containsString("application/problem+json")));
        }
    }

    @Test
    void unsafeOrMalformedLongUrlsAreRejected() throws Exception {
        for (String url : new String[] {"ftp://example.com/x", "javascript:alert(1)", "not a url",
                "https://user:pw@example.com/", "http://short.test/abc1234", "https://"}) {
            mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                            .content(json(mapper, Map.of("long_url", url))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void missingOrOversizedLongUrlGivesAFieldLevelError() throws Exception {
        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasItem(startsWith("long_url:"))));

        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", "https://example.com/" + "a".repeat(2100)))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void malformedJsonIsA400WithoutLeakingParserDetails() throws Exception {
        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The request body is missing or malformed."));
    }

    @Test
    void expirationInThePastIsRejected() throws Exception {
        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", LONG_URL, "expiration_date", "2026-10-24T11:59:59Z"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("future")));
    }

    // ------------------------------------------------------------ expiry, unknown codes

    @Test
    void linkWorksUntilItsExpirationThenAnswers410EvenFromTheCache() throws Exception {
        String code = createCode(mvc, mapper, null,
                Map.of("long_url", LONG_URL, "expiration_date", "2026-10-24T13:00:00Z"));

        mvc.perform(get("/" + code)).andExpect(status().isFound());
        clock.advance(Duration.ofMinutes(59));
        mvc.perform(get("/" + code)).andExpect(status().isFound());
        clock.advance(Duration.ofMinutes(1));
        mvc.perform(get("/" + code))
                .andExpect(status().isGone())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")))
                .andExpect(jsonPath("$.title").value("Link expired"));
    }

    @Test
    void expirationDateIsEchoedBack() throws Exception {
        mvc.perform(post("/urls").contentType(MediaType.APPLICATION_JSON)
                        .content(json(mapper, Map.of("long_url", LONG_URL, "expiration_date", "2026-12-31T23:59:59Z"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expiration_date").value("2026-12-31T23:59:59Z"));
    }

    @Test
    void unknownCodeIs404AsProblemJson() throws Exception {
        mvc.perform(get("/zzzzzzz"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")))
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void aLinkCreatedAfterAMissIsFoundStraightAway() throws Exception {
        String alias = uniqueName("late");
        mvc.perform(get("/" + alias)).andExpect(status().isNotFound());

        createCode(mvc, mapper, null, Map.of("long_url", LONG_URL, "custom_alias", alias));

        mvc.perform(get("/" + alias)).andExpect(status().isFound());
    }

    // ------------------------------------------------------------ cross-cutting

    @Test
    void aSuppliedCorrelationIdIsEchoedAndAppearsInErrorBodies() throws Exception {
        mvc.perform(get("/nope12345").header("X-Correlation-Id", "trace-12345678"))
                .andExpect(header().string("X-Correlation-Id", "trace-12345678"))
                .andExpect(jsonPath("$.correlation_id").value("trace-12345678"));
    }

    @Test
    void anUnsafeCorrelationIdIsReplacedNotEchoed() throws Exception {
        mvc.perform(get("/nope12345").header("X-Correlation-Id", "bad id with spaces\tand tabs"))
                .andExpect(header().string("X-Correlation-Id", not(containsString(" "))));
    }

    @Test
    void unsupportedMethodsGetAProblemResponse() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("dave"));

        mvc.perform(put("/urls").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")));
    }

    // ------------------------------------------------------------ owned links

    @Test
    void listingRequiresAuthenticationAndShowsOnlyYourOwnLinks() throws Exception {
        String alice = registerAndLogin(mvc, mapper, uniqueName("alice"));
        String bob = registerAndLogin(mvc, mapper, uniqueName("bob"));
        String aliceCode = createCode(mvc, mapper, alice, Map.of("long_url", "https://example.com/alice"));
        String bobCode = createCode(mvc, mapper, bob, Map.of("long_url", "https://example.com/bob"));
        createCode(mvc, mapper, null, Map.of("long_url", "https://example.com/anonymous"));

        mvc.perform(get("/urls")).andExpect(status().isUnauthorized())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")));
        mvc.perform(get("/urls").header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].short_code").value(aliceCode))
                .andExpect(jsonPath("$[0].long_url").value("https://example.com/alice"))
                .andExpect(jsonPath("$[0].click_count").value(0))
                .andExpect(jsonPath("$[*].short_code", not(hasItem(bobCode))));
    }

    @Test
    void onlyTheOwnerCanDeleteAndDeletionStopsTheRedirect() throws Exception {
        String alice = registerAndLogin(mvc, mapper, uniqueName("alice"));
        String mallory = registerAndLogin(mvc, mapper, uniqueName("mallory"));
        String code = createCode(mvc, mapper, alice, Map.of("long_url", LONG_URL));
        mvc.perform(get("/" + code)).andExpect(status().isFound());

        mvc.perform(delete("/urls/" + code)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/urls/" + code).header("Authorization", "Bearer " + mallory)).andExpect(status().isForbidden());
        mvc.perform(get("/" + code)).andExpect(status().isFound());

        mvc.perform(delete("/urls/" + code).header("Authorization", "Bearer " + alice)).andExpect(status().isNoContent());
        mvc.perform(get("/" + code)).andExpect(status().isNotFound());
        mvc.perform(delete("/urls/" + code).header("Authorization", "Bearer " + alice)).andExpect(status().isNotFound());
    }

    @Test
    void anonymousLinksHaveNoOwnerAndCannotBeDeletedByAnyone() throws Exception {
        String user = registerAndLogin(mvc, mapper, uniqueName("carol"));
        String code = createCode(mvc, mapper, null, Map.of("long_url", LONG_URL));

        mvc.perform(delete("/urls/" + code).header("Authorization", "Bearer " + user)).andExpect(status().isForbidden());
        mvc.perform(get("/" + code)).andExpect(status().isFound());
    }

    @Test
    void anInvalidTokenOnAPublicEndpointIsRejectedRatherThanIgnored() throws Exception {
        var result = createLink(mvc, mapper, "not-a-real-token", Map.of("long_url", LONG_URL));

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
    }
}
