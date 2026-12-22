package co.tano.tanoops.service;

import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.github.GitHubAuth;
import co.tano.tanoops.github.GitHubAuth.DeviceCode;
import co.tano.tanoops.github.GitHubException;
import co.tano.tanoops.github.SignInException;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.security.Keychain.KeychainException;
import co.tano.tanoops.ssh.KeyService;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.KeyPair;
import java.util.Optional;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Sign-in: restores a saved GitHub sign-in, runs the device flow, keeps the token in the
 * keychain, and makes sure the personal SSH key exists. Methods block; run them on the
 * {@link BackgroundExecutor}.
 */
public final class SignInService {

    /** Who is signed in, and the public key to put on servers. */
    public record Account(GitHubApi.User user, String publicKeyLine, String keyFingerprint) {
    }

    private final GitHubAuth auth;
    private final Function<String, GitHubApi> apiForToken;
    private final Keychain keychain;
    private final KeyService keys;

    public SignInService(GitHubAuth auth, Function<String, GitHubApi> apiForToken, Keychain keychain,
            KeyService keys) {
        this.auth = auth;
        this.apiForToken = apiForToken;
        this.keychain = keychain;
        this.keys = keys;
    }

    /**
     * The saved sign-in, if its token still works. A revoked token is deleted.
     *
     * @throws IOException if GitHub cannot be reached (the token is kept; try again later)
     */
    public Optional<Account> resume() throws IOException, InterruptedException, KeychainException {
        Optional<String> token = keychain.read(Keychain.GITHUB_TOKEN);
        if (token.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(account(apiForToken.apply(token.get()).me()));
        } catch (GitHubException e) {
            if (e.isUnauthorized()) {
                keychain.delete(Keychain.GITHUB_TOKEN);
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Step 1: the code the user types at GitHub. */
    public DeviceCode start() throws IOException, InterruptedException, SignInException {
        return auth.start();
    }

    /** Step 2: waits for approval, then saves the token and prepares the SSH key. */
    public Account finish(DeviceCode code, BooleanSupplier cancelled)
            throws IOException, InterruptedException, SignInException, KeychainException {
        String token = auth.waitForToken(code, cancelled);
        GitHubApi.User user = apiForToken.apply(token).me();
        keychain.save(Keychain.GITHUB_TOKEN, token);
        return account(user);
    }

    /** Forgets the GitHub token. The SSH key stays, so servers keep working after the next sign-in. */
    public void signOut() throws KeychainException {
        keychain.delete(Keychain.GITHUB_TOKEN);
    }

    private Account account(GitHubApi.User user) throws IOException, KeychainException {
        String comment = "tanoops-" + user.login();
        KeyPair key = keys.loadOrCreate(comment);
        return new Account(user, KeyService.authorizedKeysLine(key.getPublic(), comment),
                KeyService.fingerprint(key.getPublic()));
    }

    /**
     * The OAuth app's client ID (public, not a secret): system property
     * {@code tanoops.github.clientId}, else environment variable {@code TANOOPS_GITHUB_CLIENT_ID},
     * else {@code github.clientId} in the bundled {@code /tanoops.properties}. Empty if unset.
     */
    public static String configuredClientId() {
        String value = System.getProperty("tanoops.github.clientId");
        if (value == null || value.isBlank()) {
            value = System.getenv("TANOOPS_GITHUB_CLIENT_ID");
        }
        if (value == null || value.isBlank()) {
            try (InputStream in = SignInService.class.getResourceAsStream("/tanoops.properties")) {
                if (in != null) {
                    Properties props = new Properties();
                    props.load(in);
                    value = props.getProperty("github.clientId");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return value == null ? "" : value.trim();
    }
}
