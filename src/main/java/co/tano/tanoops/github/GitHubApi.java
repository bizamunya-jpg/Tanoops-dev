package co.tano.tanoops.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Minimal REST client: who am I, deploy keys, .env.example, branch protection, and a pull
 * request that adds one file.
 */
public final class GitHubApi {

    private static final URI API = URI.create("https://api.github.com/");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern FILE_PATH = Pattern.compile("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*");
    /** A team slug: lower-case letters, digits, - and _. */
    private static final Pattern TEAM = Pattern.compile("[a-z0-9][a-z0-9_-]*");
    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9-]+/[A-Za-z0-9._-]+");
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._][A-Za-z0-9._/-]*");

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

    /**
     * A branch's protection.
     *
     * @param requiredReviews how many approving reviews a pull request needs (0: none)
     * @param pushTeams       slugs of the teams that may push or merge to it
     * @param pushUsers       logins of the people who may push or merge to it
     * @param restricted      false if anyone with write access may push or merge
     */
    public record Protection(int requiredReviews, List<String> pushTeams, List<String> pushUsers, boolean restricted) {
        public Protection {
            pushTeams = List.copyOf(pushTeams);
            pushUsers = List.copyOf(pushUsers);
        }
    }

    /** A team of an organisation: {@code slug} is what the API uses, {@code name} what people see. */
    public record Team(String slug, String name) {
    }

    /** The branch's protection; empty if it has none. Needs admin rights on the repository. */
    public Optional<Protection> branchProtection(String repo, String branch) throws IOException, InterruptedException {
        String path = branchPath(repo, branch) + "/protection";
        HttpResponse<String> response = send("GET", path, null);
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        check(response, "GET", path);
        JsonNode body = JSON.readTree(response.body());
        JsonNode restrictions = body.path("restrictions");
        List<String> teams = new ArrayList<>();
        List<String> users = new ArrayList<>();
        restrictions.path("teams").forEach(t -> teams.add(t.path("slug").asText()));
        restrictions.path("users").forEach(u -> users.add(u.path("login").asText()));
        return Optional.of(new Protection(
                body.path("required_pull_request_reviews").path("required_approving_review_count").asInt(0),
                teams, users, restrictions.isObject()));
    }

    /**
     * The teams of the organisation that owns {@code repo} (first 100).
     *
     * @throws GitHubException if the owner is a personal account: only organisations have teams
     */
    public List<Team> teams(String repo) throws IOException, InterruptedException {
        repoPath(repo);
        String org = repo.substring(0, repo.indexOf('/'));
        String path = "orgs/" + org + "/teams?per_page=100";
        HttpResponse<String> response = send("GET", path, null);
        if (response.statusCode() == 404) {
            throw new GitHubException(404, repo + " belongs to a personal account, not an organisation (or you "
                    + "cannot see " + org + "'s teams). Only an organisation's repository can limit who pushes to a "
                    + "branch.");
        }
        check(response, "GET", path);
        List<Team> teams = new ArrayList<>();
        JSON.readTree(response.body()).forEach(t -> teams.add(new Team(t.path("slug").asText(),
                t.path("name").asText(t.path("slug").asText()))));
        return teams;
    }

    /**
     * Protects {@code branch}: every change needs a pull request with {@code reviews}
     * approving reviews, and only members of {@code team} may push or merge to it. The rule
     * applies to admins too, so nobody outside the team can bypass it. Replaces the
     * branch's earlier protection settings.
     *
     * @param team the slug of a team (see {@link #teams}) that has write access to the repository
     */
    public void protectBranch(String repo, String branch, int reviews, String team)
            throws IOException, InterruptedException {
        if (reviews < 1 || reviews > 6) {
            throw new IllegalArgumentException("Reviews must be 1-6: " + reviews);
        }
        if (team == null || !TEAM.matcher(team).matches()) {
            throw new IllegalArgumentException("Not a team: " + team);
        }
        var body = JSON.createObjectNode();
        body.putNull("required_status_checks");
        body.put("enforce_admins", true);
        body.putObject("required_pull_request_reviews")
                .put("required_approving_review_count", reviews)
                .put("dismiss_stale_reviews", true);
        var restrictions = body.putObject("restrictions");
        restrictions.putArray("users");
        restrictions.putArray("teams").add(team);
        restrictions.putArray("apps");
        String path = branchPath(repo, branch) + "/protection";
        HttpResponse<String> response = send("PUT", path, body.toString());
        if (response.statusCode() == 403) {
            throw new GitHubException(403, "GitHub refused to protect " + branch + " of " + repo + ". Protecting "
                    + "branches of a private repository needs a paid GitHub plan (Pro, Team or Enterprise), and "
                    + "you must be an admin of the repository.");
        }
        if (response.statusCode() == 404) {
            throw new GitHubException(404, "Branch " + branch + " was not found in " + repo
                    + ", or you are not an admin of the repository.");
        }
        if (response.statusCode() == 422) {
            throw new GitHubException(422, "GitHub refused to limit pushes to " + branch + " to the team " + team
                    + ". The repository must belong to an organisation, and the team must have write access to "
                    + repo + " (organisation → Teams → " + team + " → Repositories).");
        }
        check(response, "PUT", path);
    }

    /**
     * Opens a pull request into {@code base} that adds one file on a new branch.
     *
     * @return the pull request's web address (an open one from an earlier attempt is reused)
     * @throws GitHubException if {@code base} already has the file
     */
    public String openPullRequestAddingFile(String repo, String base, String newBranch, String path, String content,
            String title, String description) throws IOException, InterruptedException {
        branchPath(repo, newBranch);
        if (!FILE_PATH.matcher(path).matches() || path.contains("..")) {
            throw new IllegalArgumentException("Not a file path: " + path);
        }
        String r = repoPath(repo);
        HttpResponse<String> existing = send("GET", r + "/contents/" + path + "?ref=" + base, null);
        if (existing.statusCode() == 200) {
            throw new GitHubException(409, repo + " already has " + path + " on " + base + ".");
        }
        String sha = get(branchRef(repo, base)).path("object").path("sha").asText("");
        if (sha.isEmpty()) {
            throw new GitHubException(200, "GitHub did not say which commit " + base + " is on.");
        }

        HttpResponse<String> created = send("POST", r + "/git/refs", JSON.createObjectNode()
                .put("ref", "refs/heads/" + newBranch).put("sha", sha).toString());
        if (created.statusCode() == 422) {
            String owner = repo.substring(0, repo.indexOf('/'));
            JsonNode open = get(r + "/pulls?state=open&head=" + owner + ":" + newBranch);
            if (open.isArray() && !open.isEmpty()) {
                return open.get(0).path("html_url").asText();
            }
            throw new GitHubException(422, "Branch " + newBranch + " already exists in " + repo
                    + " without an open pull request. Delete that branch on GitHub and try again.");
        }
        check(created, "POST", r + "/git/refs");

        String encoded = Base64.getEncoder().encodeToString(content.getBytes(
                StandardCharsets.UTF_8));
        HttpResponse<String> file = send("PUT", r + "/contents/" + path, JSON.createObjectNode()
                .put("message", title).put("content", encoded).put("branch", newBranch).toString());
        check(file, "PUT", r + "/contents/" + path);

        HttpResponse<String> pull = send("POST", r + "/pulls", JSON.createObjectNode()
                .put("title", title).put("head", newBranch).put("base", base).put("body", description).toString());
        check(pull, "POST", r + "/pulls");
        return JSON.readTree(pull.body()).path("html_url").asText();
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

    private static String branchPath(String repo, String branch) {
        checkBranch(branch);
        return repoPath(repo) + "/branches/" + branch;
    }

    private static String branchRef(String repo, String branch) {
        checkBranch(branch);
        return repoPath(repo) + "/git/ref/heads/" + branch;
    }

    private static void checkBranch(String branch) {
        if (branch == null || !BRANCH.matcher(branch).matches() || branch.contains("..")) {
            throw new IllegalArgumentException("Not a branch name: " + branch);
        }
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
