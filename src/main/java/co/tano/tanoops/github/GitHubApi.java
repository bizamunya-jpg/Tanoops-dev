package co.tano.tanoops.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Minimal REST client: who am I, read .env.example, branches, branch protection, open a pull request.
 */
public final class GitHubApi {

    private static final URI API = URI.create("https://api.github.com/");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The signed-in person. {@code name} may be empty. */
    public record User(long id, String login, String name) {

        /** Name if set, else login. */
        public String displayName() {
            return name == null || name.isBlank() ? login : name;
        }
    }

    private final HttpClient http;
    private final URI base;
    private final String token;

    public GitHubApi(HttpClient http, String token) {
        this(http, API, token);
    }

    /** For tests: another base URL. */
    public GitHubApi(HttpClient http, URI base, String token) {
        this.http = http;
        this.base = base;
        this.token = token;
    }

    /** Who the token belongs to. Throws {@link GitHubException} with 401 if it is no longer valid. */
    public User me() throws IOException, InterruptedException {
        JsonNode body = get("user");
        String login = body.path("login").asText("");
        if (login.isEmpty()) {
            throw new GitHubException(200, "GitHub's answer has no login");
        }
        return new User(body.path("id").asLong(), login, body.path("name").asText(""));
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Authorization", "Bearer " + token)
                .header("User-Agent", "TanoOps")
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status == 401) {
            throw new GitHubException(status, "Your GitHub sign-in has expired or was revoked. Sign in again.");
        }
        if (status >= 400) {
            throw new GitHubException(status, "GitHub request failed: GET /" + path + " (HTTP " + status + ")");
        }
        return JSON.readTree(response.body());
    }
}
