package co.tano.tanoops.ssh;

import java.io.IOException;
import java.net.SocketAddress;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.AttributeRepository;
import org.apache.sshd.common.AttributeRepository.AttributeKey;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;
import org.apache.sshd.core.CoreModuleProperties;

/**
 * Connects with password or key; runs a command and streams its output; timeouts and cancel.
 *
 * <p>Every connection checks the server key against the {@link HostKeyStore}: unknown or
 * changed keys fail with {@link HostKeyException}. Nothing from {@code ~/.ssh} (keys,
 * config, known_hosts) is used, so behaviour is the same on every laptop.
 */
public final class SshService implements AutoCloseable {

    /** Time limits for opening a connection and logging in. */
    public record Options(Duration connectTimeout, Duration authTimeout) {
        public static final Options DEFAULT = new Options(Duration.ofSeconds(10), Duration.ofSeconds(20));
    }

    /** Which server a session is for, and why its key was refused (set by the verifier). */
    private record Target(String host, int port, AtomicReference<HostKeyException> rejected) {
    }

    private static final AttributeKey<Target> TARGET = new AttributeKey<>();

    private final HostKeyStore hostKeys;
    private final Options options;
    private final SshClient client;

    public SshService(HostKeyStore hostKeys) {
        this(hostKeys, Options.DEFAULT);
    }

    public SshService(HostKeyStore hostKeys, Options options) {
        this.hostKeys = hostKeys;
        this.options = options;
        client = SshClient.setUpDefaultClient();
        client.setServerKeyVerifier(this::verify);
        client.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        client.setHostConfigEntryResolver(HostConfigEntryResolver.EMPTY);
        CoreModuleProperties.IO_CONNECT_TIMEOUT.set(client, options.connectTimeout());
        CoreModuleProperties.AUTH_TIMEOUT.set(client, options.authTimeout());
        client.start();
    }

    /** Logs in with a password (used once, as root, on a new server). */
    public SshConnection connect(String host, int port, String user, char[] password) throws IOException {
        return connect(host, port, user, session -> session.addPasswordIdentity(new String(password)));
    }

    /** Logs in with the user's personal key. */
    public SshConnection connect(String host, int port, String user, KeyPair key) throws IOException {
        return connect(host, port, user, session -> session.addPublicKeyIdentity(key));
    }

    private SshConnection connect(String host, int port, String user, Consumer<ClientSession> identity)
            throws IOException {
        Target target = new Target(host, port, new AtomicReference<>());
        ClientSession session = null;
        try {
            // The key exchange (and so the host-key check) may finish before verify() returns.
            session = client
                    .connect(user, host, port, AttributeRepository.ofKeyValuePair(TARGET, target), null)
                    .verify(options.connectTimeout())
                    .getSession();
            identity.accept(session);
            session.auth().verify(options.authTimeout());
            return new SshConnection(user + "@" + host + ":" + port, session);
        } catch (IOException | RuntimeException e) {
            if (session != null) {
                session.close(true);
            }
            HostKeyException rejected = target.rejected().get();
            if (rejected != null) {
                rejected.addSuppressed(e);
                throw rejected;
            }
            throw e;
        }
    }

    private boolean verify(ClientSession session, SocketAddress address, PublicKey key) {
        AttributeRepository context = session.getConnectionContext();
        Target target = context == null ? null : context.getAttribute(TARGET);
        if (target == null) {
            return false;
        }
        HostKeyStore.Status status = hostKeys.check(target.host(), target.port(), key);
        if (status == HostKeyStore.Status.TRUSTED) {
            return true;
        }
        target.rejected().set(new HostKeyException(target.host(), target.port(), status,
                HostKeyStore.fingerprint(key),
                hostKeys.fingerprint(target.host(), target.port()).orElse(null)));
        return false;
    }

    @Override
    public void close() {
        client.stop();
    }
}
