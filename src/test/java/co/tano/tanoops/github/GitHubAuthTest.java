package co.tano.tanoops.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.github.GitHubAuth.DeviceCode;
import co.tano.tanoops.github.SignInException.Reason;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Device-flow polling against a fake GitHub.
 */
class GitHubAuthTest {

    private static final String DEVICE = "/login/device/code";
    private static final String TOKEN = "/login/oauth/access_token";
    private static final String CODE_JSON = """
            {"device_code":"dev-123","user_code":"WDJB-MJHT","verification_uri":"https://github.com/login/device",
             "expires_in":900,"interval":5}""";
    private static final String PENDING = "{\"error\":\"authorization_pending\"}";

    private FakeGitHub github;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Duration> slept = new CopyOnWriteArrayList<>();
    private GitHubAuth auth;

    @BeforeEach
    void start() throws IOException {
        github = new FakeGitHub();
        auth = new GitHubAuth(http, github.base(), "client-abc", slept::add);
    }

    @AfterEach
    void stop() {
        github.close();
    }

    private Duration totalSlept() {
        return slept.stream().reduce(Duration.ZERO, Duration::plus);
    }

    @Test
    void startReturnsTheCodeToShow() throws Exception {
        github.on(DEVICE, 200, CODE_JSON);
        DeviceCode code = auth.start();
        assertEquals("WDJB-MJHT", code.userCode());
        assertEquals("https://github.com/login/device", code.verificationUri().toString());
        assertEquals(Duration.ofSeconds(5), code.interval());
        assertEquals("client-abc", github.requestsTo(DEVICE).getFirst().form().get("client_id"));
        assertEquals(GitHubAuth.SCOPES, github.requestsTo(DEVICE).getFirst().form().get("scope"));
        assertFalse(code.toString().contains("dev-123"), "device code must stay out of logs");
    }

    @Test
    void pollsUntilApprovedAtTheRequestedInterval() throws Exception {
        github.on(DEVICE, 200, CODE_JSON)
                .on(TOKEN, 200, PENDING)
                .on(TOKEN, 200, PENDING)
                .on(TOKEN, 200, "{\"access_token\":\"gho_xyz\",\"token_type\":\"bearer\",\"scope\":\"repo,read:org\"}");
        String token = auth.waitForToken(auth.start(), () -> false);

        assertEquals("gho_xyz", token);
        List<FakeGitHub.Request> polls = github.requestsTo(TOKEN);
        assertEquals(3, polls.size());
        assertEquals("dev-123", polls.getFirst().form().get("device_code"));
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", polls.getFirst().form().get("grant_type"));
        assertEquals(Duration.ofSeconds(15), totalSlept(), "waits 5 s before each of the 3 polls");
    }

    @Test
    void slowDownMakesPollingSlower() throws Exception {
        github.on(DEVICE, 200, CODE_JSON)
                .on(TOKEN, 200, "{\"error\":\"slow_down\",\"interval\":10}")
                .on(TOKEN, 200, "{\"access_token\":\"gho_xyz\"}");
        auth.waitForToken(auth.start(), () -> false);
        assertEquals(Duration.ofSeconds(15), totalSlept(), "5 s, then the new 10 s interval");
    }

    @Test
    void deniedExpiredAndMisconfiguredAreReported() throws Exception {
        github.on(DEVICE, 200, CODE_JSON).on(TOKEN, 200, "{\"error\":\"access_denied\"}");
        DeviceCode code = auth.start();
        assertEquals(Reason.DENIED, assertThrows(SignInException.class,
                () -> auth.waitForToken(code, () -> false)).reason());

        try (FakeGitHub other = new FakeGitHub()) {
            other.on(TOKEN, 200, "{\"error\":\"expired_token\"}");
            GitHubAuth a = new GitHubAuth(http, other.base(), "client-abc", d -> { });
            assertEquals(Reason.EXPIRED, assertThrows(SignInException.class,
                    () -> a.waitForToken(code, () -> false)).reason());
        }
        try (FakeGitHub other = new FakeGitHub()) {
            other.on(DEVICE, 200, "{\"error\":\"device_flow_disabled\",\"error_description\":\"Device flow is disabled\"}");
            GitHubAuth a = new GitHubAuth(http, other.base(), "client-abc", d -> { });
            SignInException e = assertThrows(SignInException.class, a::start);
            assertEquals(Reason.MISCONFIGURED, e.reason());
            assertTrue(e.getMessage().contains("Device flow is disabled"), e.getMessage());
        }
    }

    @Test
    void givesUpWhenTheCodeExpiresWhilePending() throws Exception {
        github.on(DEVICE, 200, """
                {"device_code":"d","user_code":"U","verification_uri":"https://github.com/login/device",
                 "expires_in":12,"interval":5}""").on(TOKEN, 200, PENDING);
        SignInException e = assertThrows(SignInException.class, () -> auth.waitForToken(auth.start(), () -> false));
        assertEquals(Reason.EXPIRED, e.reason());
        assertEquals(2, github.requestsTo(TOKEN).size(), "polls at 5 s and 10 s, gives up before 15 s");
    }

    @Test
    void cancelStopsPolling() throws Exception {
        github.on(DEVICE, 200, CODE_JSON).on(TOKEN, 200, PENDING);
        DeviceCode code = auth.start();
        SignInException e = assertThrows(SignInException.class,
                () -> auth.waitForToken(code, () -> slept.size() >= 3));
        assertEquals(Reason.CANCELLED, e.reason());
        assertEquals(0, github.requestsTo(TOKEN).size(), "cancelled within the first wait");
    }

    @Test
    void missingClientIdIsAConfigurationProblem() {
        GitHubAuth noId = new GitHubAuth(http, github.base(), "", d -> { });
        assertEquals(Reason.MISCONFIGURED, assertThrows(SignInException.class, noId::start).reason());
        assertEquals(0, github.requests.size());
    }

    @Test
    void serverErrorIsAGitHubException() {
        github.on(DEVICE, 503, "<html>down</html>");
        GitHubException e = assertThrows(GitHubException.class, auth::start);
        assertEquals(503, e.status());
    }

    @Test
    void apiMeSendsTheTokenAndReadsTheUser() throws Exception {
        github.on("/user", 200, "{\"id\":42,\"login\":\"alice\",\"name\":\"Alice A\"}");
        GitHubApi.User me = new GitHubApi(http, github.base(), "gho_xyz").me();
        assertEquals(new GitHubApi.User(42, "alice", "Alice A"), me);
        assertEquals("Bearer gho_xyz", github.requestsTo("/user").getFirst().authorization());

        try (FakeGitHub other = new FakeGitHub()) {
            other.on("/user", 401, "{\"message\":\"Bad credentials\"}");
            GitHubException e = assertThrows(GitHubException.class,
                    () -> new GitHubApi(http, other.base(), "revoked").me());
            assertTrue(e.isUnauthorized());
        }
    }
}
