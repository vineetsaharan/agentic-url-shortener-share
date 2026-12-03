package io.github.vineetsaharan.shortener.support;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Small helpers shared by the API tests. */
public final class ApiTestSupport {

    public static final String STRONG_PASSWORD = "correct horse battery staple";

    private ApiTestSupport() {
    }

    public static String uniqueName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public static String json(ObjectMapper mapper, Map<String, ?> body) throws Exception {
        return mapper.writeValueAsString(body);
    }

    public static MvcResult createLink(MockMvc mvc, ObjectMapper mapper, String token, Map<String, ?> body) throws Exception {
        var request = post("/urls").contentType(MediaType.APPLICATION_JSON).content(json(mapper, body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(request).andReturn();
    }

    /** Creates a link and returns its short code, failing the test if creation did not return 201. */
    public static String createCode(MockMvc mvc, ObjectMapper mapper, String token, Map<String, ?> body) throws Exception {
        MvcResult result = createLink(mvc, mapper, token, body);
        if (result.getResponse().getStatus() != 201) {
            throw new AssertionError("Expected 201 but got " + result.getResponse().getStatus() + ": "
                    + result.getResponse().getContentAsString());
        }
        String shortUrl = mapper.readTree(result.getResponse().getContentAsString()).get("short_url").asText();
        return shortUrl.substring(shortUrl.lastIndexOf('/') + 1);
    }

    /** Registers a fresh user and returns a valid access token. */
    public static String registerAndLogin(MockMvc mvc, ObjectMapper mapper, String username) throws Exception {
        Map<String, String> credentials = Map.of("username", username, "password", STRONG_PASSWORD);
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(json(mapper, credentials)))
                .andExpect(status().isCreated());
        return login(mvc, mapper, username);
    }

    /** Logs in an existing user created with {@link #STRONG_PASSWORD}; use after moving the clock past a token's life. */
    public static String login(MockMvc mvc, ObjectMapper mapper, String username) throws Exception {
        Map<String, String> credentials = Map.of("username", username, "password", STRONG_PASSWORD);
        MvcResult login = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(mapper, credentials))).andExpect(status().isOk()).andReturn();
        JsonNode body = mapper.readTree(login.getResponse().getContentAsString());
        return body.get("access_token").asText();
    }
}
