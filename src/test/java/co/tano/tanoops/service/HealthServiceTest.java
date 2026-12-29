package co.tano.tanoops.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.SshPool;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.ssh.TestSshServer;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dashboard status and the health check against the in-process SSH server.
 */
class HealthServiceTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String OLD = "fedcba9876543210fedcba9876543210fedcba98";
    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final Environment PROD = new Environment("prod", "main", "demo.io", "api.demo.io",
            Ports.defaultFor("prod"));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST, PROD));

    @TempDir
    Path dir;

    private TestSshServer server;
    private SshService ssh;
    private SshPool pool;
    private HealthService service;
    private final AtomicInteger statusRuns = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        KeyPair key = new KeyService(Keychain.inMemory()).loadOrCreate("tanoops-alice");
        server = new TestSshServer(key);
        server.onScript((script, args, out) -> {
            if (!script.equals(Resources.script("status.sh"))) {
                return 127;
            }
            statusRuns.incrementAndGet();
            out.println("STAT cpu 7");
            out.println("STAT mem 1000 4000");
            out.println("STAT disk 91 900");
            out.println("ITEM problem disk Disk is 91% full (900 MB free)");
            out.println("ITEM ok watcher The watcher is running");
            out.println("ENV test develop " + SHA + " ready Fix it");
            out.println("HEALTH test 200 200");
            out.println("DEPLOY 2026-12-29T09:00:00Z test RESULT deployed " + SHA + " healthy");
            return 0;
        });
        server.onCommand((command, out) -> {
            if (command.startsWith("grep -h ' RESULT '")) {
                out.println("2026-12-28T09:00:00Z test RESULT deployed " + OLD + " healthy");
                out.println("2026-12-29T09:00:00Z test RESULT deployed " + SHA + " healthy");
                out.println("2026-12-29T09:30:00Z prod RESULT failed " + SHA + " health check failed");
                out.println("not a result line");
                return 0;
            }
            return null;
        });
        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        pool = new SshPool((host, port, user) -> ssh.connect(host, port, user, key));
        service = new HealthService(HealthService.Connections.of(pool), new StepRunner(new SftpUploader()),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void stop() throws IOException {
        pool.close();
        ssh.close();
        server.close();
    }

    private LocalRegistry.Entry entry(int port) {
        return new LocalRegistry.Entry(APP, new ServerInfo("localhost", port, null, true), NOW.toString());
    }

    @Test
    void checkReadsTheServersStatus() {
        HealthService.Checked checked = service.check(entry(server.port()));
        assertTrue(checked.online());
        HealthReport r = checked.report();
        assertEquals(NOW, r.checked());
        assertEquals(7, r.machine().cpuPercent());
        assertEquals(HealthReport.Health.HEALTHY, r.environment("test").health());
        assertEquals(HealthReport.State.NOT_SET_UP, r.environment("prod").state());
        assertEquals(HealthReport.Level.PROBLEM, checked.level());
        assertEquals(checked, service.latest("demo").orElseThrow());
    }

    @Test
    void anUnreachableServerIsAResultNotAnException() throws Exception {
        int closed;
        try (ServerSocket s = new ServerSocket(0)) {
            closed = s.getLocalPort();
        }
        HealthService.Checked checked = service.check(entry(closed));
        assertFalse(checked.online());
        assertTrue(checked.error() instanceof IOException, String.valueOf(checked.error()));
        assertEquals(HealthReport.Level.PROBLEM, checked.level());
    }

    @Test
    void checkAllKeepsTheOrderAndChecksEveryServer() throws Exception {
        int closed;
        try (ServerSocket s = new ServerSocket(0)) {
            closed = s.getLocalPort();
        }
        List<HealthService.Checked> results = service.checkAll(List.of(entry(server.port()), entry(closed),
                entry(server.port())));
        assertEquals(3, results.size());
        assertTrue(results.get(0).online());
        assertFalse(results.get(1).online());
        assertTrue(results.get(2).online());
        assertEquals(2, statusRuns.get());
    }

    @Test
    void reusesThePooledConnection() {
        service.check(entry(server.port()));
        service.check(entry(server.port()));
        assertEquals(1, pool.openCount());
        assertEquals(2, statusRuns.get());
    }

    @Test
    void reconnectsWhenThePooledConnectionWentStale() throws Exception {
        SshConnection pooled = pool.get("localhost", server.port(), "root");
        pooled.close();
        assertTrue(service.check(entry(server.port())).online());
    }

    @Test
    void recentDeploysPerEnvironmentNewestFirst() throws Exception {
        Map<String, List<DeployRecord>> byEnv = service.recentDeploys(entry(server.port()));
        assertEquals(List.of("test", "prod"), List.copyOf(byEnv.keySet()));
        assertEquals(List.of(SHA, OLD), byEnv.get("test").stream().map(DeployRecord::commit).toList());
        assertEquals(DeployRecord.Result.FAILED, byEnv.get("prod").getFirst().result());
    }
}
