package co.tano.tanoops.github;

import co.tano.tanoops.github.SignInException.Reason;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Sign in with GitHub using the OAuth device flow.
 *
 * <p>{@link #start()} asks GitHub for a short code; the user enters it at
 * github.com/login/device; {@link #waitForToken} polls until they approve. No client
 * secret is involved (the client ID is public), so nothing secret ships in the app.
 */
public final class GitHubAuth {

    /** Read private repos (.env.example, branches), branch protection, pull requests; org membership. */
    public static final String SCOPES = "repo read:org";

    private static final URI GITHUB = URI.create("https://github.com/");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration SLICE = Duration.ofMillis(250);

    /** What to show the user. */
    public record DeviceCode(String deviceCode, String userCode, URI verificationUri, Duration expiresIn,
            Duration interval) {

        @Override
        public String toString() {
            return "DeviceCode[userCode=" + userCode + ", uri=" + verificationUri + "]"; // device code stays out of logs
        }
    }

    /** Waits; replaced in tests so they run instantly. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;
    private final URI base;
    private final String clientId;
    private final Sleeper sleeper;

    public GitHubAuth(HttpClient http, String clientId) {
        this(http, GITHUB, clientId, d -> Thread.sleep(d.toMillis()));
    }

    /** For tests: another base URL and sleeper. */
    public GitHubAuth(HttpClient http, URI base, String clientId, Sleeper sleeper) {
        this.http = http;
        this.base = base;
        this.clientId = clientId;
        this.sleeper = sleeper;
    }

    /** Step 1: get the code to show. */
    public DeviceCode start() throws IOException, InterruptedException, SignInException {
        if (clientId == null || clientId.isBlank()) {
            throw new SignInException(Reason.MISCONFIGURED, "TanoOps has no GitHub client ID configured.");
        }
        JsonNode body = post("login/device/code", Map.of("client_id", clientId, "scope", SCOPES));
        String error = body.path("error").asText("");
        if (!error.isEmpty()) {
            throw misconfigured(error, body);
        }
        return new DeviceCode(
                required(body, "device_code"),
                required(body, "user_code"),
                URI.create(required(body, "verification_uri")),
                Duration.ofSeconds(body.path("expires_in").asLong(900)),
                Duration.ofSeconds(Math.max(1, body.path("interval").asLong(5))));
    }

    /**
     * Step 2: poll until the user approves; returns the access token.
     *
     * @param cancelled checked often; when it turns true, this stops with {@link Reason#CANCELLED}
     */
    public String waitForToken(DeviceCode code, BooleanSupplier cancelled)
            throws IOException, InterruptedException, SignInException {
        Duration interval = code.interval();
        Duration waited = Duration.ZERO;
        while (true) {
            waited = waited.plus(pause(interval, cancelled));
            if (waited.compareTo(code.expiresIn()) > 0) {
                throw expired();
            }
            JsonNode body = post("login/oauth/access_token", Map.of(
                    "client_id", clientId,
                    "device_code", code.deviceCode(),
                    "grant_type", "urn:ietf:params:oauth:grant-type:device_code"));
            String token = body.path("access_token").asText("");
            if (!token.isEmpty()) {
                return token;
            }
            String error = body.path("error").asText("");
            switch (error) {
                case "authorization_pending" -> { }
                case "slow_down" -> interval = body.has("interval")
                        ? Duration.ofSeconds(body.get("interval").asLong())
                        : interval.plusSeconds(5);
                case "expired_token" -> throw expired();
                case "access_denied" -> throw new SignInException(Reason.DENIED,
                        "Sign-in was cancelled on GitHub.");
                default -> throw misconfigured(error, body);
            }
        }
    }

    /** Sleeps {@code total} in short slices so Cancel is quick; returns the time waited. */
    private Duration pause(Duration total, BooleanSupplier cancelled) throws InterruptedException, SignInException {
        Duration left = total;
        while (!left.isNegative() && !left.isZero()) {
            if (cancelled.getAsBoolean()) {
                throw new SignInException(Reason.CANCELLED, "Sign-in cancelled.");
            }
            Duration step = left.compareTo(SLICE) < 0 ? left : SLICE;
            sleeper.sleep(step);
            left = left.minus(step);
        }
        if (cancelled.getAsBoolean()) {
            throw new SignInException(Reason.CANCELLED, "Sign-in cancelled.");
        }
        return total;
    }

    private JsonNode post(String path, Map<String, String> form) throws IOException, InterruptedException {
        String body = new LinkedHashMap<>(form).entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "TanoOps")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json;
        try {
            json = JSON.readTree(response.body());
        } catch (IOException e) {
            throw new GitHubException(response.statusCode(), "GitHub sent an unexpected answer (HTTP "
                    + response.statusCode() + ")");
        }
        if (response.statusCode() >= 500 || json == null || !json.isObject()) {
            throw new GitHubException(response.statusCode(), "GitHub is not available right now (HTTP "
                    + response.statusCode() + ")");
        }
        return json;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String required(JsonNode body, String field) throws GitHubException {
        String value = body.path(field).asText("");
        if (value.isEmpty()) {
            throw new GitHubException(200, "GitHub's answer has no " + field);
        }
        return value;
    }

    private static SignInException expired() {
        return new SignInException(Reason.EXPIRED, "The code expired before it was entered. Start again.");
    }

    private static SignInException misconfigured(String error, JsonNode body) {
        String detail = body.path("error_description").asText(error);
        return new SignInException(Reason.MISCONFIGURED, "GitHub refused the sign-in: " + detail
                + " (" + error + "). Ask the TanoOps maintainer to check the GitHub OAuth app.");
    }
}
