package co.tano.tanoops.app;

import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.github.GitHubAuth;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.security.MasterPassword;
import co.tano.tanoops.service.BackgroundExecutor;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.service.SignInService;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SshPool;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import java.io.IOException;
import java.net.http.HttpClient;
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
    private final StepRunner steps = new StepRunner(new SftpUploader());
    private final ServerService servers = new ServerService(ssh, hostKeys, steps, keys, () -> "tanoops-" + login());
    private final SshPool sshPool;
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

    public ServerService servers() {
        return servers;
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

    private String login() {
        return account == null ? "user" : account.user().login();
    }

    // TODO add DeployService, AppService, HealthService, LogService, DiagnosisService

    @Override
    public void close() {
        sshPool.close();
        ssh.close();
        executor.close();
        http.shutdownNow();
    }
}
