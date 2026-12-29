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
}
