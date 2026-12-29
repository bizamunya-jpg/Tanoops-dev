package co.tano.tanoops.service;

import co.tano.tanoops.deploy.ServerCheck;
import co.tano.tanoops.deploy.ServerSetup;
import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.security.Keychain.KeychainException;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import java.io.IOException;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Connect, check and prepare servers (wizard pages Server, Check, Prepare).
 *
 * <p>Methods block; run them on the {@link BackgroundExecutor}. Every line of server
 * output goes to the {@code log} consumer (already masked).
 */
public final class ServerService {

    /** The account used during setup; afterwards root logs in with the user's key only. */
    public static final String ADMIN_USER = "root";

    static final Duration CHECK_TIMEOUT = Duration.ofMinutes(2);
    static final Duration PREPARE_TIMEOUT = Duration.ofMinutes(30);
    static final Duration LOCKDOWN_TIMEOUT = Duration.ofMinutes(2);

    /** The server cannot be used as it is (hosting panel, wrong OS, port 80 taken…). */
    public static final class ServerNotSuitableException extends IOException {
        public ServerNotSuitableException(String message) {
            super(message);
        }
    }

    /** The user's public key: the line to give a lead, and its fingerprint. */
    public record PublicKeyInfo(String line, String fingerprint) {
    }

    private final SshService ssh;
    private final HostKeyStore hostKeys;
    private final StepRunner runner;
    private final KeyService keys;
    private final Supplier<String> keyComment;

    /**
     * @param keyComment comment for the user's key, e.g. {@code tanoops-<github login>}
     */
    public ServerService(SshService ssh, HostKeyStore hostKeys, StepRunner runner, KeyService keys,
            Supplier<String> keyComment) {
        this.ssh = ssh;
        this.hostKeys = hostKeys;
        this.runner = runner;
        this.keys = keys;
        this.keyComment = keyComment;
    }

    /**
     * Page 1: log in with the root password. For a new server this throws
     * {@link co.tano.tanoops.ssh.HostKeyException} with status UNKNOWN: show the
     * fingerprint, and if the user confirms, call {@link #trust} and try again.
     */
    public SshConnection connectWithPassword(ServerInfo server, char[] password) throws IOException {
        return ssh.connect(server.host(), server.port(), ADMIN_USER, password);
    }

    /** Remembers the fingerprint the user confirmed. */
    public void trust(ServerInfo server, String fingerprint) {
        hostKeys.trust(server.host(), server.port(), fingerprint);
    }

    /** Logs in as root with the user's key (works once the server is prepared). */
    public SshConnection connectWithKey(ServerInfo server) throws IOException {
        return ssh.connect(server.host(), server.port(), ADMIN_USER, key());
    }

    /** The user's public key (created on first use), for Settings and team access. */
    public PublicKeyInfo publicKey() throws IOException {
        KeyPair key = key();
        return new PublicKeyInfo(KeyService.authorizedKeysLine(key.getPublic(), keyComment.get()),
                KeyService.fingerprint(key.getPublic()));
    }

    /** Page 2: the read-only check. */
    public ServerCheck.Report check(SshConnection connection, Consumer<String> log) throws IOException {
        List<String> lines = new ArrayList<>();
        int exit = run(connection, ServerCheck.step(), line -> {
            lines.add(line);
            log.accept(line);
        }, CHECK_TIMEOUT);
        ServerCheck.Report report = ServerCheck.parse(lines);
        if (exit != 0 || !report.complete()) {
            throw new IOException("The server check did not finish (exit code " + exit + "). See the log.");
        }
        return report;
    }

    /**
     * Page 3: installs everything and the user's key, logs in again with that key, and
     * only then turns off password login. Returns the server marked as prepared.
     *
     * @param passwordConnection the root-password connection from page 1
     */
    public ServerInfo prepare(SshConnection passwordConnection, ServerInfo server, Consumer<String> log)
            throws IOException {
        String comment = keyComment.get();
        KeyPair key = key();
        Step.Script prepare = ServerSetup.prepare(KeyService.authorizedKeysLine(key.getPublic(), comment));
        int exit = run(passwordConnection, prepare, log, PREPARE_TIMEOUT);
        if (exit == ServerSetup.EXIT_UNSUITABLE) {
            throw new ServerNotSuitableException("The server is not suitable; nothing was changed. See the log.");
        }
        if (exit != 0) {
            throw new IOException("Preparing the server failed (exit code " + exit + "). See the log; "
                    + "it is safe to try again.");
        }

        log.accept("── Checking that your key works before turning off password login");
        try (SshConnection byKey = connectWithKey(server)) {
            exit = run(byKey, ServerSetup.disablePasswordLogin(), log, LOCKDOWN_TIMEOUT);
        }
        if (exit != 0) {
            throw new IOException("Could not turn off password login (exit code " + exit + "). "
                    + "Your key works; see the log.");
        }
        String fingerprint = hostKeys.fingerprint(server.host(), server.port()).orElse(server.fingerprint());
        return new ServerInfo(server.host(), server.port(), fingerprint, true);
    }

    private int run(SshConnection connection, Step step, Consumer<String> log, Duration timeout)
            throws IOException {
        log.accept("── " + step.label());
        return runner.run(connection, ADMIN_USER, step, log, timeout);
    }

    private KeyPair key() throws IOException {
        try {
            return keys.loadOrCreate(keyComment.get());
        } catch (KeychainException e) {
            throw new IOException(e.getMessage(), e);
        }
    }
}
