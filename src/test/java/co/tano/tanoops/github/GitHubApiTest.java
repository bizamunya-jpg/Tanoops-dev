package co.tano.tanoops.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Deploy keys: the server's read-only key is added once.
 */
class GitHubApiTest {

    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample tanoops-deploy@vps";
    private static final String PATH = "/repos/tano/demo/keys";

    private FakeGitHub github;
    private GitHubApi api;

    @BeforeEach
    void start() throws Exception {
        github = new FakeGitHub();
        api = new GitHubApi(HttpClient.newHttpClient(), github.base(), "gho_token");
    }

    @AfterEach
    void stop() {
        github.close();
    }

    @Test
    void addsAReadOnlyKeyWithoutTheComment() throws Exception {
        github.on(PATH, 200, "[{\"id\":1,\"title\":\"other\",\"key\":\"ssh-ed25519 AAAAother\",\"read_only\":true}]")
                .on(PATH, 201, "{\"id\":2}");
        assertTrue(api.addDeployKey("tano/demo", "TanoOps vps", KEY));
        FakeGitHub.Request post = github.requestsTo(PATH).get(1);
        assertEquals("POST", post.method());
        assertEquals("Bearer gho_token", post.authorization());
        JsonNode body = new ObjectMapper().readTree(post.body());
        assertEquals("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample", body.path("key").asText());
        assertEquals("TanoOps vps", body.path("title").asText());
        assertTrue(body.path("read_only").asBoolean());
    }

    @Test
    void keyAlreadyThereIsNotAddedAgain() throws Exception {
        github.on(PATH, 200, "[{\"id\":1,\"title\":\"TanoOps vps\",\"key\":\"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\"}]");
        assertFalse(api.addDeployKey("tano/demo", "TanoOps vps", KEY));
        assertEquals(1, github.requestsTo(PATH).size());
    }

    @Test
    void clearErrors() throws Exception {
        github.on(PATH, 404, "{\"message\":\"Not Found\"}");
        GitHubException notFound = assertThrows(GitHubException.class, () -> api.addDeployKey("tano/demo", "t", KEY));
        assertTrue(notFound.getMessage().contains("tano/demo was not found, or you are not an admin"),
                notFound.getMessage());

        github.close();
        github = new FakeGitHub();
        api = new GitHubApi(HttpClient.newHttpClient(), github.base(), "gho_token");
        github.on(PATH, 200, "[]").on(PATH, 422, "{\"message\":\"key is already in use\"}");
        GitHubException inUse = assertThrows(GitHubException.class, () -> api.addDeployKey("tano/demo", "t", KEY));
        assertTrue(inUse.getMessage().contains("already used by another repository"));

        assertThrows(IllegalArgumentException.class, () -> api.addDeployKey("../x", "t", KEY));
    }

    @Test
    void readsEnvExample() throws Exception {
        github.on("/repos/tano/demo/contents/.env.example", 200, "DATABASE_URL=\nSECRET_KEY=\n");
        assertEquals(java.util.Optional.of("DATABASE_URL=\nSECRET_KEY=\n"), api.fileText("tano/demo", ".env.example"));

        github.on("/repos/tano/demo/contents/missing.txt", 404, "{}").on("/repos/tano/demo", 200, "{}");
        assertEquals(java.util.Optional.empty(), api.fileText("tano/demo", "missing.txt"));

        github.on("/repos/tano/gone/contents/.env.example", 404, "{}");
        assertThrows(GitHubException.class, () -> api.fileText("tano/gone", ".env.example"),
                "a missing repository is an error, not an empty file");
        assertThrows(IllegalArgumentException.class, () -> api.fileText("tano/demo", "../secrets"));
    }

    // ---- Branch protection and the build check pull request ----

    private static final String PROTECTION = "/repos/tano/demo/branches/main/protection";

    @Test
    void readsBranchProtection() throws Exception {
        assertTrue(api.branchProtection("tano/demo", "main").isEmpty(), "404: not protected");
        github.on(PROTECTION, 200, "{\"required_pull_request_reviews\":{\"required_approving_review_count\":2}}")
                .on(PROTECTION, 200, "{\"required_pull_request_reviews\":{\"required_approving_review_count\":1},"
                        + "\"restrictions\":{\"teams\":[{\"slug\":\"leads\"}],\"users\":[{\"login\":\"alice\"}],"
                        + "\"apps\":[]}}");
        GitHubApi.Protection reviewsOnly = api.branchProtection("tano/demo", "main").orElseThrow();
        assertEquals(2, reviewsOnly.requiredReviews());
        assertFalse(reviewsOnly.restricted(), "no restrictions: anyone with write access may merge");

        GitHubApi.Protection restricted = api.branchProtection("tano/demo", "main").orElseThrow();
        assertTrue(restricted.restricted());
        assertEquals(List.of("leads"), restricted.pushTeams());
        assertEquals(List.of("alice"), restricted.pushUsers());
    }

    @Test
    void onlyTheLeadsTeamMayPushOrMergeAdminsIncluded() throws Exception {
        github.on(PROTECTION, 200, "{}");
        api.protectBranch("tano/demo", "main", 1, "leads");
        FakeGitHub.Request put = github.requestsTo(PROTECTION).getFirst();
        assertEquals("PUT", put.method());
        JsonNode body = new ObjectMapper().readTree(put.body());
        assertEquals(1, body.path("required_pull_request_reviews").path("required_approving_review_count").asInt());
        assertEquals("[\"leads\"]", body.path("restrictions").path("teams").toString());
        assertEquals("[]", body.path("restrictions").path("users").toString(), "no one outside the team");
        assertEquals("[]", body.path("restrictions").path("apps").toString());
        assertTrue(body.path("enforce_admins").asBoolean(), "admins outside the team cannot bypass it");
        assertTrue(body.has("required_status_checks"), "GitHub requires the field, even if null");
    }

    @Test
    void protectionProblemsAreExplained() throws Exception {
        github.on(PROTECTION, 403, "{\"message\":\"Upgrade to GitHub Pro\"}")
                .on(PROTECTION, 422, "{\"message\":\"Validation Failed\"}");
        GitHubException plan = assertThrows(GitHubException.class,
                () -> api.protectBranch("tano/demo", "main", 1, "leads"));
        assertTrue(plan.getMessage().contains("paid GitHub plan"), plan.getMessage());

        GitHubException access = assertThrows(GitHubException.class,
                () -> api.protectBranch("tano/demo", "main", 1, "leads"));
        assertTrue(access.getMessage().contains("write access") && access.getMessage().contains("organisation"),
                access.getMessage());

        assertThrows(IllegalArgumentException.class, () -> api.protectBranch("tano/demo", "main;rm", 1, "leads"));
        assertThrows(IllegalArgumentException.class, () -> api.protectBranch("tano/demo", "main", 1, "Leads Team"));
        assertThrows(IllegalArgumentException.class, () -> api.protectBranch("tano/demo", "main", 1, null));
    }

    @Test
    void listsTheOrganisationsTeams() throws Exception {
        github.on("/orgs/tano/teams", 200, "[{\"slug\":\"leads\",\"name\":\"Leads\"},{\"slug\":\"interns\"}]");
        assertEquals(List.of(new GitHubApi.Team("leads", "Leads"), new GitHubApi.Team("interns", "interns")),
                api.teams("tano/demo"));

        GitHubException personal = assertThrows(GitHubException.class, () -> api.teams("alice/site"));
        assertTrue(personal.getMessage().contains("personal account"), personal.getMessage());
    }

    @Test
    void opensAPullRequestAddingOneFile() throws Exception {
        String file = "/repos/tano/demo/contents/.github/workflows/build.yml";
        github.on("/repos/tano/demo/git/ref/heads/main", 200, "{\"object\":{\"sha\":\"abc123\"}}")
                .on("/repos/tano/demo/git/refs", 201, "{}")
                .on(file, 404, "{}").on(file, 201, "{}")
                .on("/repos/tano/demo/pulls", 201, "{\"html_url\":\"https://github.com/tano/demo/pull/7\"}");
        String url = api.openPullRequestAddingFile("tano/demo", "main", "tanoops/check", ".github/workflows/build.yml",
                "name: Build\n", "Add a build check", "Why");
        assertEquals("https://github.com/tano/demo/pull/7", url);

        JsonNode ref = new ObjectMapper().readTree(github.requestsTo("/repos/tano/demo/git/refs").getFirst().body());
        assertEquals("refs/heads/tanoops/check", ref.path("ref").asText());
        assertEquals("abc123", ref.path("sha").asText());
        FakeGitHub.Request put = github.requestsTo(file).get(1);
        assertEquals("PUT", put.method());
        JsonNode content = new ObjectMapper().readTree(put.body());
        assertEquals("name: Build\n", new String(java.util.Base64.getDecoder().decode(content.path("content").asText()),
                java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("tanoops/check", content.path("branch").asText());
        JsonNode pull = new ObjectMapper().readTree(github.requestsTo("/repos/tano/demo/pulls").getFirst().body());
        assertEquals("main", pull.path("base").asText());
        assertEquals("tanoops/check", pull.path("head").asText());
    }

    @Test
    void aFileAlreadyThereIsNotAddedAgain() throws Exception {
        github.on("/repos/tano/demo/contents/ci.yml", 200, "{}");
        GitHubException e = assertThrows(GitHubException.class, () -> api.openPullRequestAddingFile("tano/demo",
                "main", "tanoops/check", "ci.yml", "x", "t", "d"));
        assertTrue(e.getMessage().contains("already has ci.yml"), e.getMessage());
        assertTrue(github.requestsTo("/repos/tano/demo/git/refs").isEmpty());
    }

    @Test
    void anOpenPullRequestFromAnEarlierTryIsReused() throws Exception {
        github.on("/repos/tano/demo/git/ref/heads/main", 200, "{\"object\":{\"sha\":\"abc123\"}}")
                .on("/repos/tano/demo/git/refs", 422, "{\"message\":\"Reference already exists\"}")
                .on("/repos/tano/demo/pulls", 200, "[{\"html_url\":\"https://github.com/tano/demo/pull/3\"}]");
        assertEquals("https://github.com/tano/demo/pull/3", api.openPullRequestAddingFile("tano/demo", "main",
                "tanoops/check", "ci.yml", "x", "t", "d"));
    }
}
