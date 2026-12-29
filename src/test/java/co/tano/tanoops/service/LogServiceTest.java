package co.tano.tanoops.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.ssh.TestSshServer;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Following logs over SSH: lines arrive masked, stop ends the stream, errors are reported.
 */
class LogServiceTest {

    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST));

    @TempDir
    Path dir;

    private TestSshServer server;
    private SshService ssh;
    private LogService service;
    private LocalRegistry.Entry entry;
    private final AtomicBoolean released = new AtomicBoolean();
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Throwable> ended = new CompletableFuture<>();

    @BeforeEach
    void start() throws Exception {
        KeyPair key = new KeyService(Keychain.inMemory()).loadOrCreate("tanoops-alice");
        server = new TestSshServer(key);
        server.onCommand((command, out) -> {
            if (command.endsWith("ps -a --services")) {
                out.println("frontend");
                out.println("backend");
                return 0;
            }
            if (command.contains(" logs --follow ")) {
                out.println("backend-1 | started");
                out.println("backend-1 | DB_PASSWORD=hunter2");
                for (int i = 0; i < 200 && !released.get(); i++) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        return 130;
                    }
                }
                return 0;
            }
            if (command.startsWith("tail -n 1000 -F /var/log/tanoops/deploy.log")) {
                out.println("no such file");
                return 1;
            }
            return null;
        });
        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        service = new LogService(s -> ssh.connect(s.host(), s.port(), "root", key), new StepRunner(new SftpUploader()));
        entry = new LocalRegistry.Entry(APP, new ServerInfo("localhost", server.port(), null, true), "now");
    }

    @AfterEach
    void stop() throws IOException {
        released.set(true);
        ssh.close();
        server.close();
    }

    @Test
    void listsTheServices() throws Exception {
        assertEquals(List.of("backend", "frontend"), service.services(entry, TEST));
    }

    @Test
    void followsUntilStoppedAndMasksSecrets() throws Exception {
        LogService.Stream stream = service.follow(entry, TEST, LogService.Source.CONTAINERS, "backend", lines::add,
                ended::complete);
        waitFor(() -> lines.size() >= 3);
        assertTrue(lines.get(0).startsWith("── test logs (backend)"), lines.get(0));
        assertEquals("backend-1 | started", lines.get(1));
        assertEquals("backend-1 | DB_PASSWORD=****", lines.get(2));
        assertTrue(stream.running());
        stream.stop();
        assertNull(ended.get(5, TimeUnit.SECONDS), "a stopped stream ends without an error");
        stream.join(Duration.ofSeconds(5));
        assertFalse(stream.running());
    }

    @Test
    void aLogThatFailsReportsAnError() throws Exception {
        service.follow(entry, TEST, LogService.Source.DEPLOY, null, lines::add, ended::complete);
        Throwable error = ended.get(5, TimeUnit.SECONDS);
        assertTrue(error instanceof IOException, String.valueOf(error));
        assertTrue(error.getMessage().contains("exit code 1"), error.getMessage());
        assertTrue(lines.contains("no such file"));
    }

    @Test
    void anUnreachableServerReportsAnError() throws Exception {
        LocalRegistry.Entry gone = new LocalRegistry.Entry(APP, new ServerInfo("localhost", 1, null, true), "now");
        service.follow(gone, TEST, LogService.Source.CONTAINERS, null, lines::add, ended::complete);
        assertTrue(ended.get(30, TimeUnit.SECONDS) instanceof IOException);
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out");
            }
            Thread.sleep(20);
        }
    }
}
