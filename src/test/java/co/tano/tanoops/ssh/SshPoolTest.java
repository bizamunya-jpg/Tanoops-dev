package co.tano.tanoops.ssh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One connection per server, reused; reconnects when closed.
 */
class SshPoolTest {

    @TempDir
    Path dir;

    private TestSshServer server;
    private SshService ssh;
    private SshPool pool;
    private final AtomicInteger connects = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        KeyPair key = KeyService.generate();
        server = new TestSshServer(key);
        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        pool = new SshPool((host, port, user) -> {
            connects.incrementAndGet();
            return ssh.connect(host, port, user, key);
        });
    }

    @AfterEach
    void stop() throws IOException {
        pool.close();
        ssh.close();
        server.close();
    }

    @Test
    void reusesTheOpenConnection() throws IOException {
        SshConnection first = pool.get("localhost", server.port(), TestSshServer.USER);
        SshConnection second = pool.get("LOCALHOST", server.port(), TestSshServer.USER);
        assertSame(first, second);
        assertEquals(1, connects.get());
        assertEquals(0, second.run("echo ok", line -> { }, Duration.ofSeconds(10)));
    }

    @Test
    void reconnectsAfterTheConnectionCloses() throws IOException {
        SshConnection first = pool.get("localhost", server.port(), TestSshServer.USER);
        first.close();
        SshConnection second = pool.get("localhost", server.port(), TestSshServer.USER);
        assertNotSame(first, second);
        assertEquals(2, connects.get());
        assertEquals(1, pool.openCount());
    }

    @Test
    void callersAtTheSameTimeShareOneConnection() throws Exception {
        List<CompletableFuture<SshConnection>> calls = IntStream.range(0, 20)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                    try {
                        return pool.get("localhost", server.port(), TestSshServer.USER);
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                }))
                .toList();
        SshConnection first = calls.getFirst().get();
        for (CompletableFuture<SshConnection> call : calls) {
            assertSame(first, call.get());
        }
        assertEquals(1, connects.get());
    }

    @Test
    void failedConnectIsNotCachedAndEvictCloses() throws IOException {
        assertThrows(IOException.class, () -> pool.get("localhost", server.port(), "nobody"));
        assertEquals(0, pool.openCount());

        SshConnection c = pool.get("localhost", server.port(), TestSshServer.USER);
        pool.evict("localhost", server.port(), TestSshServer.USER);
        assertEquals(false, c.isOpen());
        assertEquals(0, pool.openCount());
    }

    @Test
    void closedPoolRefusesWork() {
        pool.close();
        assertThrows(IllegalStateException.class, () -> pool.get("localhost", server.port(), TestSshServer.USER));
    }
}
