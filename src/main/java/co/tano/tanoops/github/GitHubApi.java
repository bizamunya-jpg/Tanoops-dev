package co.tano.tanoops.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Minimal REST client: who am I, deploy keys; later .env.example, branches, branch protection, pull requests.
 */
public final class GitHubApi {

    private static final URI API = URI.create("https://api.github.com/");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern FILE_PATH = Pattern.compile("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*");
    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9-]+/[A-Za-z0-9._-]+");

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

    /** A deploy key of a repository. {@code key} is {@code <type> <base64>} (GitHub drops the comment). */
    public record DeployKey(long id, String title, String key, boolean readOnly) {
    }

    /** The repository's deploy keys. Needs admin rights on the repository. */
    public List<DeployKey> deployKeys(String repo) throws IOException, InterruptedException {
        List<DeployKey> keys = new ArrayList<>();
        for (JsonNode k : get(repoPath(repo) + "/keys?per_page=100")) {
            keys.add(new DeployKey(k.path("id").asLong(), k.path("title").asText(""), k.path("key").asText(""),
                    k.path("read_only").asBoolean(true)));
        }
        return keys;
    }

    /**
     * Adds a read-only deploy key unless the repository already has it.
     *
     * @return true if it was added, false if it was already there
     */
    public boolean addDeployKey(String repo, String title, String publicKeyLine)
            throws IOException, InterruptedException {
        String key = keyOnly(publicKeyLine);
        for (DeployKey existing : deployKeys(repo)) {
            if (keyOnly(existing.key()).equals(key)) {
                return false;
            }
        }
        String body = JSON.createObjectNode()
                .put("title", title)
                .put("key", key)
                .put("read_only", true)
                .toString();
        HttpResponse<String> response = send("POST", repoPath(repo) + "/keys", body);
        if (response.statusCode() == 422) {
            throw new GitHubException(422, "GitHub refused the server's key for " + repo
                    + ": it is already used by another repository.");
        }
        check(response, "POST", repoPath(repo) + "/keys");
        return true;
    }

    /**
     * A text file from the repository's default branch (e.g. {@code .env.example}); empty if
     * the repository has no such file.
     */
    public Optional<String> fileText(String repo, String path) throws IOException, InterruptedException {
        if (!FILE_PATH.matcher(path).matches() || path.contains("..")) {
            throw new IllegalArgumentException("Not a file path: " + path);
        }
        String apiPath = repoPath(repo) + "/contents/" + path;
        HttpResponse<String> response = send("GET", apiPath, null, "application/vnd.github.raw+json");
        if (response.statusCode() == 404) {
            // No such file, or no such repository / no access: tell the two apart.
            get(repoPath(repo));
            return Optional.empty();
        }
        check(response, "GET", apiPath);
        return Optional.of(response.body());
    }

    /** {@code <type> <base64>} without the comment. */
    static String keyOnly(String line) {
        String[] words = line.strip().split("\\s+");
        if (words.length < 2) {
            throw new IllegalArgumentException("Not a public key line");
        }
        return words[0] + " " + words[1];
    }

    private static String repoPath(String repo) {
        if (!REPO.matcher(repo).matches()) {
            throw new IllegalArgumentException("Not a repository name: " + repo);
        }
        return "repos/" + repo;
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        HttpResponse<String> response = send("GET", path, null);
        check(response, "GET", path);
        return JSON.readTree(response.body());
    }

    private HttpResponse<String> send(String method, String path, String jsonBody)
            throws IOException, InterruptedException {
        return send(method, path, jsonBody, "application/vnd.github+json");
    }

    private HttpResponse<String> send(String method, String path, String jsonBody, String accept)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", accept)
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Authorization", "Bearer " + token)
                .header("User-Agent", "TanoOps")
                .header("Content-Type", "application/json")
                .method(method, jsonBody == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void check(HttpResponse<String> response, String method, String path) throws GitHubException {
        int status = response.statusCode();
        if (status == 401) {
            throw new GitHubException(status, "Your GitHub sign-in has expired or was revoked. Sign in again.");
        }
        if (status == 404 && path.startsWith("repos/")) {
            String[] parts = path.split("[/?]");
            throw new GitHubException(status, "GitHub repository " + parts[1] + "/" + parts[2]
                    + " was not found, or you are not an admin of it.");
        }
        if (status >= 400) {
            int q = path.indexOf('?');
            throw new GitHubException(status, "GitHub request failed: " + method + " /"
                    + (q < 0 ? path : path.substring(0, q)) + " (HTTP " + status + ")");
        }
    }
}
