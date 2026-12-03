package io.github.vineetsaharan.shortener.auth;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.vineetsaharan.shortener.support.MutableClock;
import io.github.vineetsaharan.shortener.support.TestClockConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static io.github.vineetsaharan.shortener.support.ApiTestSupport.STRONG_PASSWORD;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.json;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.registerAndLogin;
import static io.github.vineetsaharan.shortener.support.ApiTestSupport.uniqueName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestClockConfig.class)
class AuthApiTest {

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

    private MvcResult register(String username, String password) throws Exception {
        return mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json(mapper, Map.of("username", username, "password", password)))).andReturn();
    }

    private MvcResult login(String username, String password) throws Exception {
        return mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(mapper, Map.of("username", username, "password", password)))).andReturn();
    }

    // ------------------------------------------------------------ registration

    @Test
    void registrationCreatesAnAccountAndNeverEchoesCredentials() throws Exception {
        MvcResult result = register(uniqueName("alice"), STRONG_PASSWORD);

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        assertThat(result.getResponse().getContentAsString()).isEmpty();
    }

    @Test
    void usernamesAreCaseInsensitiveSoDuplicatesAreRejected() throws Exception {
        String username = uniqueName("Bob");
        assertThat(register(username, STRONG_PASSWORD).getResponse().getStatus()).isEqualTo(201);

        MvcResult duplicate = register(username.toUpperCase(), STRONG_PASSWORD);

        assertThat(duplicate.getResponse().getStatus()).isEqualTo(409);
        assertThat(duplicate.getResponse().getContentAsString()).doesNotContain(STRONG_PASSWORD);
    }

    @Test
    void weakOrInvalidCredentialsAreRejectedWithAClearReason() throws Exception {
        String name = uniqueName("carol");
        assertThat(register(name, "short").getResponse().getStatus()).isEqualTo(400);
        assertThat(register(name, "password1234").getResponse().getContentAsString()).contains("too common");
        assertThat(register(name, "my " + name + " passphrase").getResponse().getContentAsString()).contains("username");
        assertThat(register("x y", STRONG_PASSWORD).getResponse().getStatus()).isEqualTo(400);
        assertThat(register("", STRONG_PASSWORD).getResponse().getStatus()).isEqualTo(400);
    }

    // ------------------------------------------------------------ login

    @Test
    void loginReturnsAShortLivedBearerTokenThatOpensProtectedEndpoints() throws Exception {
        String username = uniqueName("dave");
        register(username, STRONG_PASSWORD);

        MvcResult result = login(username, STRONG_PASSWORD);
        JsonNode body = mapper.readTree(result.getResponse().getContentAsString());

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(body.get("token_type").asText()).isEqualTo("Bearer");
        assertThat(body.get("expires_in").asLong()).isEqualTo(900);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("password").doesNotContain("$2");
        mvc.perform(get("/urls").header("Authorization", "Bearer " + body.get("access_token").asText()))
                .andExpect(status().isOk());
    }

    @Test
    void loginIsCaseInsensitiveOnUsername() throws Exception {
        String username = uniqueName("Erin");
        register(username, STRONG_PASSWORD);

        assertThat(login(username.toUpperCase(), STRONG_PASSWORD).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void wrongPasswordAndUnknownUserGetTheSameResponseSoUsernamesCannotBeProbed() throws Exception {
        String username = uniqueName("frank");
        register(username, STRONG_PASSWORD);

        MvcResult wrongPassword = login(username, "this is not the password");
        MvcResult unknownUser = login(uniqueName("nobody"), STRONG_PASSWORD);

        assertThat(wrongPassword.getResponse().getStatus()).isEqualTo(401);
        assertThat(unknownUser.getResponse().getStatus()).isEqualTo(401);
        JsonNode a = mapper.readTree(wrongPassword.getResponse().getContentAsString());
        JsonNode b = mapper.readTree(unknownUser.getResponse().getContentAsString());
        assertThat(a.get("detail")).isEqualTo(b.get("detail"));
        assertThat(a.get("title")).isEqualTo(b.get("title"));
    }

    @Test
    void repeatedFailuresLockTheAccountThenItRecoversAfterTheLockDuration() throws Exception {
        String username = uniqueName("grace");
        register(username, STRONG_PASSWORD);

        for (int i = 0; i < 5; i++) {
            assertThat(login(username, "wrong password " + i).getResponse().getStatus()).isEqualTo(401);
        }
        MvcResult locked = login(username, STRONG_PASSWORD);

        assertThat(locked.getResponse().getStatus()).as("correct password is refused while locked").isEqualTo(429);
        assertThat(locked.getResponse().getHeader("Retry-After")).isNotNull();
        assertThat(Long.parseLong(locked.getResponse().getHeader("Retry-After"))).isBetween(1L, 900L);
        assertThat(locked.getResponse().getContentType()).contains("application/problem+json");

        clock.advance(Duration.ofMinutes(16));
        assertThat(login(username, STRONG_PASSWORD).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aSuccessfulLoginResetsTheFailureCount() throws Exception {
        String username = uniqueName("heidi");
        register(username, STRONG_PASSWORD);

        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++) {
                assertThat(login(username, "wrong password " + i).getResponse().getStatus()).isEqualTo(401);
            }
            assertThat(login(username, STRONG_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        }
    }

    @Test
    void malformedLoginBodiesAreRejected() throws Exception {
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content("nope"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------ token validation

    @Test
    void requestsWithoutATokenGetAProblemJson401() throws Exception {
        mvc.perform(get("/urls"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Content-Type", containsString("application/problem+json")))
                .andExpect(jsonPath("$.correlation_id").exists());
    }

    @Test
    void tamperedTokensAreRejected() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("ivan"));
        String tampered = token.substring(0, token.length() - 3) + (token.endsWith("AAA") ? "BBB" : "AAA");

        mvc.perform(get("/urls").header("Authorization", "Bearer " + tampered)).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredTokensAreRejected() throws Exception {
        String token = registerAndLogin(mvc, mapper, uniqueName("judy"));
        mvc.perform(get("/urls").header("Authorization", "Bearer " + token)).andExpect(status().isOk());

        clock.advance(Duration.ofMinutes(15).plusSeconds(31));

        mvc.perform(get("/urls").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
    }

    @Test
    void tokensSignedWithAnotherKeyAreRejected() throws Exception {
        NimbusJwtEncoder foreign = new NimbusJwtEncoder(new ImmutableSecret<>(
                new SecretKeySpec("a-completely-different-signing-key-32b".getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(TokenService.ISSUER).subject("1")
                .issuedAt(clock.instant()).expiresAt(clock.instant().plusSeconds(600)).build();
        String forged = foreign.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();

        mvc.perform(get("/urls").header("Authorization", "Bearer " + forged)).andExpect(status().isUnauthorized());
    }

    @Test
    void tokensFromAnotherIssuerAreRejectedEvenIfSignedCorrectly() throws Exception {
        NimbusJwtEncoder sameKey = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(
                "test-only-signing-key-that-is-at-least-32-bytes".getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("someone-else").subject("1")
                .issuedAt(clock.instant()).expiresAt(clock.instant().plusSeconds(600)).build();
        String token = sameKey.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();

        mvc.perform(get("/urls").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
    }

    @Test
    void passwordsAreStoredHashedNotInPlainText(@Autowired UserRepository users) throws Exception {
        String username = uniqueName("kate");
        register(username, STRONG_PASSWORD);

        String stored = users.findByUsername(username).orElseThrow().getPasswordHash();

        assertThat(stored).startsWith("$2").doesNotContain(STRONG_PASSWORD);
    }
}
