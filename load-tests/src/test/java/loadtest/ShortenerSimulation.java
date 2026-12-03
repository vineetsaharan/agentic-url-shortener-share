package loadtest;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.details;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

/**
 * Load against a running shortener. The headline requirement is redirects under 100 ms, so that is asserted on the 95th
 * percentile; creation is allowed more because it writes and hashes nothing slower than a database round trip.
 *
 * <p>Settings (system properties, so CI and laptops can differ without editing code):
 * {@code baseUrl} (default http://localhost:8080), {@code redirectRate} (users/s, default 200), {@code createRate} (default 10),
 * {@code durationSeconds} (default 30), {@code seedUrls} (default 100), {@code redirectP95Ms} (default 100),
 * {@code createP95Ms} (default 400).
 *
 * <p>Before the load starts, one account is registered and a set of short links is created through the real API; the
 * redirect traffic then reads those links, so it measures the cache and database path a real client would hit.
 */
public class ShortenerSimulation extends Simulation {

    private static final String BASE_URL = System.getProperty("baseUrl", "http://localhost:8080");
    private static final int REDIRECT_RATE = Integer.getInteger("redirectRate", 200);
    private static final int CREATE_RATE = Integer.getInteger("createRate", 10);
    private static final int DURATION_SECONDS = Integer.getInteger("durationSeconds", 30);
    private static final int SEED_URLS = Integer.getInteger("seedUrls", 100);
    private static final int REDIRECT_P95_MS = Integer.getInteger("redirectP95Ms", 100);
    private static final int CREATE_P95_MS = Integer.getInteger("createP95Ms", 400);

    /** One run per JVM; filled in by {@link #before}. */
    private static volatile String accessToken = "";
    private static volatile List<String> seededCodes = List.of();

    private static final Pattern TOKEN = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SHORT_URL = Pattern.compile("\"short_url\"\\s*:\\s*\"[^\"]*/([^/\"]+)\"");

    private final HttpProtocolBuilder protocol = http.baseUrl(BASE_URL)
            .disableFollowRedirect() // the 302 itself is what is measured, not the page it points to
            .acceptHeader("application/json");

    private final ScenarioBuilder redirects = scenario("redirects")
            .exec(session -> session.set("code", pickCode()))
            .exec(http("redirect").get("/#{code}").check(status().is(302)))
            .exec(session -> session.set("missing", "nx" + UUID.randomUUID().toString().replace("-", "").substring(0, 8)))
            .doIf(session -> ThreadLocalRandom.current().nextInt(20) == 0) // about 5% of traffic is for links that do not exist
            .then(http("redirect-unknown").get("/#{missing}").check(status().is(404)));

    private final ScenarioBuilder creations = scenario("creations")
            .exec(session -> session.set("target", "https://example.com/load/" + UUID.randomUUID()))
            .exec(http("create")
                    .post("/urls")
                    .header("Authorization", session -> "Bearer " + accessToken)
                    .header("Content-Type", "application/json")
                    .body(StringBody("{\"long_url\":\"#{target}\"}"))
                    .check(status().is(201)));

    {
        setUp(
                redirects.injectOpen(
                        rampUsersPerSec(1).to(REDIRECT_RATE).during(Duration.ofSeconds(Math.max(5, DURATION_SECONDS / 6))),
                        constantUsersPerSec(REDIRECT_RATE).during(Duration.ofSeconds(DURATION_SECONDS))),
                creations.injectOpen(constantUsersPerSec(CREATE_RATE).during(Duration.ofSeconds(DURATION_SECONDS))))
                .protocols(protocol)
                .assertions(
                        global().successfulRequests().percent().is(100.0),
                        details("redirect").responseTime().percentile(95).lt(REDIRECT_P95_MS),
                        details("create").responseTime().percentile(95).lt(CREATE_P95_MS));
    }

    // ------------------------------------------------------------------ set-up through the real API

    @Override
    public void before() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        String username = "load-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "Load-" + UUID.randomUUID();
        String credentials = "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";

        post(client, "/auth/register", credentials, null, 201);
        String login = post(client, "/auth/login", credentials, null, 200);
        accessToken = firstGroup(TOKEN, login, "login did not return an access token (is step-up sign-in being triggered?)");

        List<String> codes = new ArrayList<>();
        for (int i = 0; i < SEED_URLS; i++) {
            String body = post(client, "/urls", "{\"long_url\":\"https://example.com/seed/" + i + "\"}", accessToken, 201);
            codes.add(firstGroup(SHORT_URL, body, "create did not return a short url"));
        }
        seededCodes = List.copyOf(codes);
        System.out.println("Seeded " + codes.size() + " links for the redirect traffic.");
    }

    private static String pickCode() {
        List<String> codes = seededCodes;
        return codes.get(ThreadLocalRandom.current().nextInt(codes.size()));
    }

    private static String post(HttpClient client, String path, String json, String token, int expectedStatus) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE_URL + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != expectedStatus) {
                throw new IllegalStateException("Set-up call " + path + " returned " + response.statusCode()
                        + " instead of " + expectedStatus + ". Is the shortener running at " + BASE_URL + "?");
            }
            return response.body();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot reach the shortener at " + BASE_URL + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during set-up", e);
        }
    }

    private static String firstGroup(Pattern pattern, String text, String failure) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException(failure);
        }
        return matcher.group(1);
    }
}
