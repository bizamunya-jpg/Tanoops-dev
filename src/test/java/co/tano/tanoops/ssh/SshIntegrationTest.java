package co.tano.tanoops.ssh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real SSH against an in-process server: password/key login, exit codes, big output.
 */
class SshIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path dir;

    private KeyPair userKey;
    private TestSshServer server;
    private SshService ssh;

    @BeforeEach
    void start() throws IOException, GeneralSecurityException {
        userKey = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
        server = new TestSshServer(userKey);
        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
    }

    @AfterEach
    void stop() throws IOException {
        ssh.close();
        server.close();
    }

    private SshConnection byPassword() throws IOException {
        return ssh.connect("localhost", server.port(), TestSshServer.USER, TestSshServer.PASSWORD.toCharArray());
    }

    @Test
    void passwordLoginRunsCommandAndStreamsOutput() throws IOException {
        List<String> lines = new CopyOnWriteArrayList<>();
        try (SshConnection c = byPassword()) {
            assertTrue(c.isOpen());
            assertEquals(0, c.run("echo hello world", lines::add, TIMEOUT));
        }
        assertEquals(List.of("hello world"), lines);
    }

    @Test
    void keyLogin() throws IOException {
        try (SshConnection c = ssh.connect("localhost", server.port(), TestSshServer.USER, userKey)) {
            assertEquals(0, c.run("echo ok", line -> { }, TIMEOUT));
        }
    }

    @Test
    void wrongPasswordAndUnknownKeyAreRefused() throws GeneralSecurityException {
        assertThrows(IOException.class, () -> ssh.connect("localhost", server.port(), TestSshServer.USER,
                "wrong".toCharArray()));
        KeyPair otherKey = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
        assertThrows(IOException.class, () -> ssh.connect("localhost", server.port(), TestSshServer.USER,
                otherKey));
    }

    @Test
    void exitCodeAndStderrAreReported() throws IOException {
        List<String> lines = new CopyOnWriteArrayList<>();
        try (SshConnection c = byPassword()) {
            assertEquals(3, c.run("fail 3", lines::add, TIMEOUT));
            assertEquals(127, c.run("nonsense", lines::add, TIMEOUT));
        }
        assertEquals(List.of("oops", "unknown command"), lines);
    }

    @Test
    void largeOutputArrivesCompleteAndInOrder() throws IOException {
        int count = 50_000;
        List<String> lines = new CopyOnWriteArrayList<>();
        try (SshConnection c = byPassword()) {
            assertEquals(0, c.run("lines " + count, lines::add, Duration.ofSeconds(60)));
        }
        assertEquals(count, lines.size());
        assertEquals("line 1", lines.getFirst());
        assertEquals("line " + count, lines.getLast());
    }

    @Test
    void lastLineWithoutNewlineIsDelivered() throws IOException {
        List<String> lines = new CopyOnWriteArrayList<>();
        try (SshConnection c = byPassword()) {
            c.run("partial", lines::add, TIMEOUT);
        }
        assertEquals(List.of("first", "no newline"), lines);
    }

    @Test
    void secretsAreMaskedInOutput() throws IOException {
        List<String> lines = new CopyOnWriteArrayList<>();
        try (SshConnection c = byPassword()) {
            c.run("echo DB_PASSWORD=hunter2", lines::add, TIMEOUT);
        }
        assertEquals(List.of("DB_PASSWORD=****"), lines);
    }

    @Test
    void slowCommandTimesOutAndConnectionStaysUsable() throws IOException {
        try (SshConnection c = byPassword()) {
            long start = System.nanoTime();
            assertThrows(CommandTimeoutException.class,
                    () -> c.run("sleep 10000", line -> { }, Duration.ofMillis(300)));
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
            assertEquals(0, c.run("echo still here", line -> { }, TIMEOUT));
        }
    }

    @Test
    void cancelStopsRunningCommand() throws Exception {
        try (SshConnection c = byPassword()) {
            CompletableFuture<Integer> running = CompletableFuture.supplyAsync(() -> {
                try {
                    return c.run("sleep 10000", line -> { }, TIMEOUT);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(300);
            c.cancel();
            ExecutionException e = assertThrows(ExecutionException.class, () -> running.get(5, TimeUnit.SECONDS));
            assertTrue(e.getCause() instanceof CancellationException, e.getCause().toString());
            assertEquals(0, c.run("echo after cancel", line -> { }, TIMEOUT));
        }
    }

    @Test
    void commandsCanRunAtTheSameTime() throws Exception {
        try (SshConnection c = byPassword()) {
            long start = System.nanoTime();
            List<CompletableFuture<Integer>> runs = List.of(1, 2, 3, 4).stream()
                    .map(i -> CompletableFuture.supplyAsync(() -> {
                        try {
                            return c.run("sleep 500", line -> { }, TIMEOUT);
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    }))
                    .toList();
            for (CompletableFuture<Integer> run : runs) {
                assertEquals(0, run.get(10, TimeUnit.SECONDS));
            }
            assertTrue(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(1800));
        }
    }
}
