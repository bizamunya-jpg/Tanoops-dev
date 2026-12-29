package co.tano.tanoops.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.deploy.Diagnosis;
import co.tano.tanoops.deploy.Diagnosis.Area;
import co.tano.tanoops.deploy.Diagnosis.Finding;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport.Level;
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
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The diagnosis from DNS to the server, with fake DNS and ports and the in-process SSH server.
 */
class DiagnosisServiceTest {

    private static final String SERVER_IP = "127.0.0.1";
    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final Environment PROD = new Environment("prod", "main", "demo.io", "api.demo.io",
            Ports.defaultFor("prod"));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST, PROD));

    @TempDir
    Path dir;

    private TestSshServer server;
    private SshService ssh;
    private KeyPair key;
    private HostKeyStore hostKeys;
    private final Map<String, String> dns = new HashMap<>();
    private final Set<Integer> closedPorts = new HashSet<>();
    private final List<String> scriptArgs = new CopyOnWriteArrayList<>();
    private final List<Finding> live = new CopyOnWriteArrayList<>();
    private volatile List<String> serverOutput = List.of("FIND ok disk Disk 40% used");

    @BeforeEach
    void start() throws Exception {
        key = new KeyService(Keychain.inMemory()).loadOrCreate("tanoops-alice");
        server = new TestSshServer(key);
        server.onScript((script, args, out) -> {
            if (!script.equals(Resources.script("diagnose.sh"))) {
                return 127;
            }
            scriptArgs.addAll(args);
            serverOutput.forEach(out::println);
            return 0;
        });
        hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust(SERVER_IP, server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        for (String d : List.of("test.demo.io", "api.test.demo.io", "demo.io", "api.demo.io")) {
            dns.put(d, SERVER_IP);
        }
    }

    @AfterEach
    void stop() throws IOException {
        ssh.close();
        server.close();
    }

    private DiagnosisService service() {
        DiagnosisService.Resolver resolver = name -> {
            String ip = dns.get(name);
            if (ip == null) {
                throw new UnknownHostException(name);
            }
            return List.of(InetAddress.getByName(ip));
        };
        DiagnosisService.Probe probe = (host, port, timeout) -> !closedPorts.contains(port);
        return new DiagnosisService(resolver, probe, s -> ssh.connect(s.host(), s.port(), "root", key),
                new StepRunner(new SftpUploader()));
    }

    private Diagnosis.Report diagnose(String env) {
        LocalRegistry.Entry entry = new LocalRegistry.Entry(APP, new ServerInfo(SERVER_IP, server.port(), null, true),
                "now");
        return service().diagnose(entry, env, live::add);
    }

    private static Finding find(Diagnosis.Report r, String id) {
        return r.findings().stream().filter(f -> f.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + id + " in\n" + r.text()));
    }

    @Test
    void aStoppedContainerIsNamedAsTheCause() {
        serverOutput = List.of(
                "FIND ok disk Disk 40% used",
                "FIND ok docker Docker is running",
                "FIND problem container:test Container demo-test-backend-1 is stopped (Exited (137) 3 minutes ago)",
                "DETAIL container:test DB_PASSWORD=hunter2 refused",
                "FIND problem health:test The test backend on 127.0.0.1:8200/health does not answer");
        Diagnosis.Report r = diagnose("test");
        assertEquals(List.of("test"), scriptArgs);
        Finding cause = r.cause().orElseThrow();
        assertEquals("container:test", cause.id(), r.text());
        assertEquals(List.of("DB_PASSWORD=**** refused"), cause.evidence(), "evidence is masked");
        assertEquals(Level.OK, find(r, "login").level());
        assertEquals(Level.OK, find(r, "host-key").level());
        assertEquals(Level.OK, find(r, "dns:api.test.demo.io").level());
        assertFalse(r.findings().stream().anyMatch(f -> f.id().equals("dns:demo.io")), "only the chosen env");
        assertEquals(r.findings(), live, "every finding was reported as it was found");
    }

    @Test
    void checksRunFromTheOutsideIn() {
        Diagnosis.Report r = diagnose(null);
        assertEquals(List.of("all"), scriptArgs);
        List<Area> areas = r.findings().stream().map(Finding::area).distinct().toList();
        assertEquals(List.of(Area.DNS, Area.NETWORK, Area.SSH, Area.HOST_KEY, Area.SERVER), areas);
        assertTrue(r.cause().isEmpty(), r.text());
    }

    @Test
    void aDomainWithoutARecordOrPointingElsewhere() {
        dns.remove("api.test.demo.io");
        dns.put("test.demo.io", "203.0.113.50");
        Diagnosis.Report r = diagnose("test");
        Finding wrong = find(r, "dns:test.demo.io");
        assertEquals(Level.PROBLEM, wrong.level());
        assertTrue(wrong.message().contains("points at 203.0.113.50, not at the server"), wrong.message());
        assertTrue(wrong.fix().contains("change the A record"), wrong.fix());
        assertTrue(find(r, "dns:api.test.demo.io").message().contains("has no DNS record"));
        assertEquals(Level.OK, find(r, "login").level(), "DNS problems do not stop the other checks");
    }

    @Test
    void anUnreachableServerStopsAfterTheNetwork() {
        closedPorts.add(server.port());
        Diagnosis.Report r = diagnose("test");
        Finding cause = r.cause().orElseThrow();
        assertEquals("ssh-port", cause.id());
        assertTrue(cause.fix().contains("GoDaddy"), cause.fix());
        assertTrue(scriptArgs.isEmpty(), "nothing ran on the server");
        assertFalse(r.findings().stream().anyMatch(f -> f.area() == Area.SSH));
    }

    @Test
    void closedWebPortIsAProblemButTheServerIsStillChecked() {
        closedPorts.add(80);
        closedPorts.add(443);
        Diagnosis.Report r = diagnose("test");
        assertEquals("http-port", r.cause().orElseThrow().id());
        assertEquals(Level.WARNING, find(r, "https-port").level());
        assertEquals(List.of("test"), scriptArgs);
    }

    @Test
    void aChangedServerIdentityStopsTheDiagnosis() throws Exception {
        KeyPair other = new KeyService(Keychain.inMemory()).loadOrCreate("other");
        hostKeys = new HostKeyStore(dir.resolve("known_hosts2"));
        hostKeys.trust(SERVER_IP, server.port(), HostKeyStore.fingerprint(other.getPublic()));
        ssh.close();
        ssh = new SshService(hostKeys);
        Diagnosis.Report r = diagnose("test");
        Finding cause = r.cause().orElseThrow();
        assertEquals(Area.HOST_KEY, cause.area(), r.text());
        assertTrue(cause.message().contains("identity changed"), cause.message());
        assertTrue(scriptArgs.isEmpty());
    }

    @Test
    void aRefusedKeyIsExplained() throws Exception {
        KeyPair stranger = new KeyService(Keychain.inMemory()).loadOrCreate("stranger");
        key = stranger;
        Diagnosis.Report r = diagnose("test");
        Finding cause = r.cause().orElseThrow();
        assertEquals("login", cause.id(), r.text());
        assertTrue(cause.message().contains("refused your key"), cause.message());
    }

    @Test
    void anUnknownServerNameStopsAtDns() {
        LocalRegistry.Entry entry = new LocalRegistry.Entry(APP, new ServerInfo("vps.example.invalid", 22, null,
                true), "now");
        Diagnosis.Report r = service().diagnose(entry, "test", f -> { });
        assertEquals("server-dns", r.cause().orElseThrow().id());
        assertEquals(1, r.findings().size());
    }
}
