package co.tano.tanoops.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.github.GitHubAuth;
import co.tano.tanoops.github.GitHubException;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.KeyService;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Saved sign-in, device flow end to end, sign-out; GitHub is faked locally.
 */
class SignInServiceTest {

    private HttpServer github;
    private URI base;
    /** What GET /user answers: [status, body]. */
    private final AtomicReference<Object[]> user = new AtomicReference<>(
            new Object[] {200, "{\"id\":7,\"login\":\"alice\",\"name\":\"\"}"});
    private final HttpClient http = HttpClient.newHttpClient();
    private final Keychain keychain = Keychain.inMemory();
    private SignInService service;

    @BeforeEach
    void start() throws IOException {
        github = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        github.createContext("/login/device/code", ex -> reply(ex, 200, """
                {"device_code":"d","user_code":"ABCD-EFGH","verification_uri":"https://github.com/login/device",
                 "expires_in":900,"interval":1}"""));
        github.createContext("/login/oauth/access_token", ex -> reply(ex, 200, "{\"access_token\":\"gho_new\"}"));
        github.createContext("/user", ex -> {
            Object[] answer = user.get();
            reply(ex, (Integer) answer[0], (String) answer[1]);
        });
        github.start();
        base = URI.create("http://127.0.0.1:" + github.getAddress().getPort() + "/");
        service = new SignInService(new GitHubAuth(http, base, "client", d -> { }),
                token -> new GitHubApi(http, base, token), keychain, new KeyService(keychain));
    }

    @AfterEach
    void stop() {
        github.stop(0);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String body) throws IOException {
        ex.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void noSavedTokenMeansSignInNeeded() throws Exception {
        assertEquals(Optional.empty(), service.resume());
    }

    @Test
    void deviceFlowSavesTokenAndCreatesKey() throws Exception {
        SignInService.Account account = service.finish(service.start(), () -> false);

        assertEquals("alice", account.user().login());
        assertEquals("alice", account.user().displayName());
        assertEquals(Optional.of("gho_new"), keychain.read(Keychain.GITHUB_TOKEN));
        assertTrue(account.publicKeyLine().matches("ssh-ed25519 \\S+ tanoops-alice"), account.publicKeyLine());
        assertTrue(account.keyFingerprint().startsWith("SHA256:"));

        // Next start: the saved token is used, and the same key comes back.
        SignInService.Account resumed = service.resume().orElseThrow();
        assertEquals(account.publicKeyLine(), resumed.publicKeyLine());
    }

    @Test
    void revokedTokenIsForgotten() throws Exception {
        keychain.save(Keychain.GITHUB_TOKEN, "gho_old");
        user.set(new Object[] {401, "{\"message\":\"Bad credentials\"}"});
        assertEquals(Optional.empty(), service.resume());
        assertEquals(Optional.empty(), keychain.read(Keychain.GITHUB_TOKEN));
    }

    @Test
    void gitHubOutageKeepsTheToken() throws Exception {
        keychain.save(Keychain.GITHUB_TOKEN, "gho_old");
        user.set(new Object[] {502, "bad gateway"});
        assertThrows(GitHubException.class, service::resume);
        assertEquals(Optional.of("gho_old"), keychain.read(Keychain.GITHUB_TOKEN));
    }

    @Test
    void signOutForgetsTokenButKeepsKey() throws Exception {
        SignInService.Account account = service.finish(service.start(), () -> false);
        service.signOut();
        assertEquals(Optional.empty(), keychain.read(Keychain.GITHUB_TOKEN));
        assertTrue(keychain.read(Keychain.SSH_PRIVATE_KEY).isPresent());
        assertEquals(account.publicKeyLine(), service.finish(service.start(), () -> false).publicKeyLine());
    }

    @Test
    void clientIdCanComeFromASystemProperty() {
        String old = System.getProperty("tanoops.github.clientId");
        try {
            System.setProperty("tanoops.github.clientId", " Iv1.abc ");
            assertEquals("Iv1.abc", SignInService.configuredClientId());
        } finally {
            if (old == null) {
                System.clearProperty("tanoops.github.clientId");
            } else {
                System.setProperty("tanoops.github.clientId", old);
            }
        }
    }
}
