package co.tano.tanoops.app;

import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.github.GitHubAuth;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.security.MasterPassword;
import co.tano.tanoops.service.AppService;
import co.tano.tanoops.service.BackgroundExecutor;
import co.tano.tanoops.service.DeployService;
import co.tano.tanoops.service.DiagnosisService;
import co.tano.tanoops.service.HealthService;
import co.tano.tanoops.service.LogService;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.service.SignInService;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SshPool;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import javafx.application.HostServices;

/**
 * Creates the shared services once and hands them to screens.
 */
public final class AppContext implements AutoCloseable {

    private final HostServices hostServices;
    private final BackgroundExecutor executor = new BackgroundExecutor();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .build();
    private final Keychain keychain = Keychain.system();
    private final KeyService keys = new KeyService(keychain);
    private final MasterPassword masterPassword = MasterPassword.inUserHome();
    private final HostKeyStore hostKeys = HostKeyStore.inUserHome();
    private final SshService ssh = new SshService(hostKeys);
    private final SftpUploader files = new SftpUploader();
    private final StepRunner steps = new StepRunner(files);
    private final ServerService servers = new ServerService(ssh, hostKeys, steps, keys, () -> "tanoops-" + login());
    private final DeployService deploys = new DeployService(steps, this::registerDeployKey);
    private final AppService apps = new AppService(LocalRegistry.inUserHome(), this::github, servers::connectWithKey,
            steps, files, deploys);
    private final SshPool sshPool;
    private final HealthService health;
    private final LogService logs;
    private final DiagnosisService diagnosis;
    private final SignInService signIn;
    private volatile SignInService.Account account;

    public AppContext(HostServices hostServices) {
        this.hostServices = hostServices;
        this.signIn = new SignInService(new GitHubAuth(http, SignInService.configuredClientId()),
                token -> new GitHubApi(http, token), keychain, keys);
        this.sshPool = new SshPool((host, port, user) -> {
            try {
                return ssh.connect(host, port, user, keys.loadOrCreate("tanoops-" + login()));
            } catch (Keychain.KeychainException e) {
                throw new IOException(e.getMessage(), e);
            }
        });
        this.health = new HealthService(HealthService.Connections.of(sshPool), steps);
        this.logs = new LogService(servers::connectWithKey, steps);
        this.diagnosis = new DiagnosisService(DiagnosisService.Resolver.SYSTEM, DiagnosisService.Probe.SYSTEM,
                servers::connectWithKey, steps);
    }

    /** Where TanoOps keeps its files on this computer (apps.json, known_hosts, master-password). */
    public static Path dataFolder() {
        return Path.of(System.getProperty("user.home"), ".tanoops");
    }

    public BackgroundExecutor executor() {
        return executor;
    }

    /** Opens links in the user's browser. */
    public HostServices hostServices() {
        return hostServices;
    }

    public SignInService signIn() {
        return signIn;
    }

    public MasterPassword masterPassword() {
        return masterPassword;
    }

    public SshService ssh() {
        return ssh;
    }

    /** Servers whose fingerprint the user confirmed ({@code ~/.tanoops/known_hosts}). */
    public HostKeyStore hostKeys() {
        return hostKeys;
    }

    public ServerService servers() {
        return servers;
    }

    public AppService apps() {
        return apps;
    }

    public DeployService deploys() {
        return deploys;
    }

    public StepRunner steps() {
        return steps;
    }

    public SshPool sshPool() {
        return sshPool;
    }

    /** The signed-in account; empty before sign-in. */
    public Optional<SignInService.Account> account() {
        return Optional.ofNullable(account);
    }

    void signedIn(SignInService.Account account) {
        this.account = account;
    }

    /** The GitHub login, or "user" before sign-in (used in key comments). */
    private String login() {
        return account == null ? "user" : account.user().login();
    }

    /** The GitHub API with the saved sign-in; empty when not signed in. */
    private Optional<GitHubApi> github() throws IOException {
        try {
            return keychain.read(Keychain.GITHUB_TOKEN).map(token -> new GitHubApi(http, token));
        } catch (Keychain.KeychainException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    /** Adds the server's key to the repository with the saved GitHub sign-in. */
    private boolean registerDeployKey(String repo, String title, String key) throws IOException, InterruptedException {
        GitHubApi api = github().orElseThrow(DeployService.NotSignedInException::new);
        return api.addDeployKey(repo, title, key);
    }

    /** Server and environment status (dashboard, app detail, health check on sign-in). */
    public HealthService health() {
        return health;
    }

    public LogService logs() {
        return logs;
    }

    public DiagnosisService diagnosis() {
        return diagnosis;
    }

    @Override
    public void close() {
        sshPool.close();
        ssh.close();
        executor.close();
        http.shutdownNow();
    }
}
