package co.tano.tanoops.service;

import co.tano.tanoops.Posix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Operations on a running app against the in-process SSH/SFTP server: edit values,
 * change settings, roll back. Only the chosen environment is touched.
 */
class AppServiceTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String OLD = "fedcba9876543210fedcba9876543210fedcba98";
    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final Environment PROD = new Environment("prod", "main", "demo.io", "api.demo.io",
            Ports.defaultFor("prod"));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST, PROD));
    private static final String PROD_ENV = "DB_PASSWORD=prod-secret\n";

    @TempDir
    Path dir;

    private Path root;
    private TestSshServer server;
    private SshService ssh;
    private LocalRegistry registry;
    private AppService service;
    private LocalRegistry.Entry entry;
    private final List<String> ran = new CopyOnWriteArrayList<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile int deployExit;
    private volatile String deployResult = "RESULT restarted " + SHA + " healthy";
    private volatile boolean hasCertificate;
    private volatile int portsExit;
    private KeyPair key;

    @BeforeEach
    void start() throws Exception {
        Posix.assumeFileModes(dir); // uploads check their mode
        root = dir.resolve("server");
        for (String d : List.of("apps/demo/test", "apps/demo/prod", "etc/tanoops/nginx")) {
            Files.createDirectories(root.resolve(d));
        }
        Files.writeString(root.resolve("apps/demo/test/.env"), "# Written by TanoOps\nDB_PASSWORD=old\n"
                + "API_URL='https://api.test.demo.io'\n\n# Added by TanoOps\nAPP_NAME=demo\nFRONTEND_PORT=3200\n");
        Files.writeString(root.resolve("apps/demo/prod/.env"), PROD_ENV);

        key = new KeyService(Keychain.inMemory()).loadOrCreate("tanoops-alice");
        server = new TestSshServer(key, root);
        server.onScript((script, args, out) -> {
            ran.add("script " + args);
            if (args.size() == 3 && args.get(0).equals("demo-test") && portsExit != 0) {
                out.println("Port 3300 is already used by node.");
                return portsExit;
            }
            return 0;
        });
        server.onCommand((command, out) -> {
            ran.add(command);
            if (command.contains("/opt/tanoops/deploy.sh")) {
                out.println(deployResult);
                return deployExit;
            }
            if (command.startsWith("test -e ")) {
                return hasCertificate ? 0 : 1;
            }
            if (command.startsWith("grep -h ' RESULT '")) {
                out.println("2026-12-28T09:00:00Z test RESULT deployed " + OLD + " healthy");
                out.println("2026-12-29T09:00:00Z test RESULT deployed " + SHA + " healthy");
                return 0;
            }
            return command.startsWith("chown ") || command.startsWith("certbot ") ? 0 : null;
        });
        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        StepRunner runner = new StepRunner(new SftpUploader());
        registry = new LocalRegistry(dir.resolve("apps.json"));
        service = new AppService(registry, Optional::empty, s -> ssh.connect(s.host(), s.port(), "root", key),
                runner, new SftpUploader(), new DeployService(runner, (r, t, k) -> true), Clock.fixed(NOW,
                        ZoneOffset.UTC));
        entry = service.save(APP, new ServerInfo("localhost", server.port(), null, true));
    }

    @AfterEach
    void stop() throws IOException {
        if (server == null) {
            return; // skipped
        }
        ssh.close();
        server.close();
    }

    @Test
    void valuesAreReadFromTheServerWithoutTanoOpsOwn() throws Exception {
        AppService.Values values = service.values(entry, "test");
        assertEquals(Map.of("DB_PASSWORD", "old", "API_URL", "https://api.test.demo.io"), values.values());
        assertEquals(List.of("DB_PASSWORD", "API_URL"), values.names());
        assertFalse(values.exampleRead(), "not signed in: the form uses the file's names");
        assertTrue(ran.isEmpty(), "read over SFTP only: " + ran);
    }

    /** The stage's test: change a value, roll back a release; production untouched. */
    @Test
    void changeAValueThenRollBackAndProductionIsUntouched() throws Exception {
        Map<String, String> values = new LinkedHashMap<>(service.values(entry, "test").values());
        values.put("DB_PASSWORD", "new 'secret'");
        DeployRecord restarted = service.saveValues(entry, "test", values, log::add);
        assertEquals(DeployRecord.Result.RESTARTED, restarted.result());

        Path env = root.resolve("apps/demo/test/.env");
        String written = Files.readString(env);
        assertTrue(written.contains("DB_PASSWORD=\"new 'secret'\"\n"), written);
        assertTrue(written.contains("APP_ENV=test\n"), "TanoOps's values are written again");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(env)));
        assertTrue(ran.contains("sudo -n -u deploy -H /opt/tanoops/deploy.sh 'test' --restart"), ran.toString());

        List<DeployRecord> choices = service.rollbackChoices(entry, "test");
        assertEquals(List.of(OLD), choices.stream().map(DeployRecord::commit).toList());
        deployResult = "RESULT rollback " + OLD + " healthy";
        DeployRecord back = service.rollback(entry, "test", OLD, null, log::add);
        assertEquals(DeployRecord.Result.ROLLBACK, back.result());
        assertTrue(ran.contains("sudo -n -u deploy -H /opt/tanoops/deploy.sh 'test' --to " + OLD), ran.toString());

        assertEquals(PROD_ENV, Files.readString(root.resolve("apps/demo/prod/.env")), "production's .env untouched");
        assertTrue(ran.stream().noneMatch(c -> c.contains("'prod'") || c.contains("demo-prod")), ran.toString());
        assertTrue(log.stream().noneMatch(l -> l.contains("secret")), "values never in the log: " + log);
    }

    @Test
    void anUnhealthyRestartIsAFailure() {
        deployExit = 1;
        deployResult = "RESULT failed " + SHA + " not healthy after the restart";
        DeployService.DeployFailedException e = assertThrows(DeployService.DeployFailedException.class,
                () -> service.saveValues(entry, "test", Map.of("DB_PASSWORD", "x"), log::add));
        assertEquals(DeployRecord.Result.FAILED, e.record().orElseThrow().result());
    }

    @Test
    void productionRollbackNeedsTheTypedName() {
        assertThrows(IllegalArgumentException.class, () -> service.rollback(entry, "prod", OLD, "demo2", log::add));
        assertTrue(ran.stream().noneMatch(c -> c.contains("deploy.sh")), ran.toString());
    }

    @Test
    void newPortsAndDomainRewriteTheEnvironmentAndAreSaved() throws Exception {
        Environment after = new Environment("test", "develop", "qa.demo.io", "api.qa.demo.io", new Ports(3300, 8300));
        AppService.SettingsResult result = service.changeSettings(entry, after, log::add);

        assertEquals(after, result.entry().app().environment("test").orElseThrow());
        assertEquals(after, registry.find("demo").orElseThrow().app().environment("test").orElseThrow(), "saved");
        assertEquals(PROD, registry.find("demo").orElseThrow().app().environment("prod").orElseThrow());
        assertNull(result.httpsProblem());

        assertTrue(ran.contains("script [demo-test, 3300, 8300]"), "ports checked: " + ran);
        String conf = Files.readString(root.resolve("etc/tanoops/test.conf"));
        assertTrue(conf.contains("FRONTEND_DOMAIN=qa.demo.io\n") && conf.contains("BACKEND_PORT=8300\n"), conf);
        String envFile = Files.readString(root.resolve("apps/demo/test/.env"));
        assertTrue(envFile.contains("DB_PASSWORD=old\n"), "the person's values are kept: " + envFile);
        assertTrue(envFile.contains("APP_DOMAIN=qa.demo.io\n") && envFile.contains("FRONTEND_PORT=3300\n"), envFile);
        assertTrue(Files.readString(root.resolve("etc/tanoops/nginx/demo-test.conf")).contains("server_name qa.demo.io;"));
        assertTrue(ran.stream().anyMatch(c -> c.endsWith("'test' --restart")), "same branch: restart");
        assertTrue(ran.stream().noneMatch(c -> c.startsWith("certbot")), "no certificate before, none now");
    }

    @Test
    void aNewBranchIsDeployedAndHttpsIsPutBack() throws Exception {
        hasCertificate = true;
        deployResult = "RESULT deployed " + SHA + " healthy";
        Environment after = new Environment("test", "release", "test.demo.io", "api.test.demo.io",
                Ports.defaultFor("test"));
        service.changeSettings(entry, after, log::add);
        assertTrue(ran.stream().anyMatch(c -> c.endsWith("'test' --force")), ran.toString());
        assertTrue(ran.stream().anyMatch(c -> c.startsWith("certbot ") && c.contains("--cert-name 'demo-test'")),
                ran.toString());
        assertFalse(ran.stream().anyMatch(c -> c.startsWith("script [demo-test, ")), "same ports: no port check");
    }

    @Test
    void portsInUseStopBeforeAnythingChanges() throws Exception {
        portsExit = 1;
        Environment after = new Environment("test", "develop", "test.demo.io", "api.test.demo.io", new Ports(3300, 8300));
        IOException e = assertThrows(IOException.class, () -> service.changeSettings(entry, after, log::add));
        assertTrue(e.getMessage().contains("already used"), e.getMessage());
        assertFalse(Files.exists(root.resolve("etc/tanoops/test.conf")));
        assertEquals(TEST, registry.find("demo").orElseThrow().app().environment("test").orElseThrow());
    }

    @Test
    void settingsThatChangeNothingOrClashAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> service.changeSettings(entry, TEST, log::add));
        Environment clash = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
                new Ports(3000, 8200));
        assertThrows(IllegalArgumentException.class, () -> service.changeSettings(entry, clash, log::add),
                "3000 is production's port");
    }

    // ---- Add existing app ------------------------------------------------------------

    private void serverConfiguration() throws IOException {
        Path etc = root.resolve("etc/tanoops");
        Files.writeString(etc.resolve("app.conf"), co.tano.tanoops.deploy.DeployPlan.appConfig(APP));
        Files.writeString(etc.resolve("test.conf"), co.tano.tanoops.deploy.DeployPlan.envConfig(TEST));
        Files.writeString(etc.resolve("prod.conf"), co.tano.tanoops.deploy.DeployPlan.envConfig(PROD));
    }

    /** A teammate's TanoOps: its own registry and known servers, the same server. */
    private AppService teammate(LocalRegistry theirs, HostKeyStore theirKeys, KeyPair theirKey) {
        SshService theirSsh = new SshService(theirKeys);
        return new AppService(theirs, Optional::empty, s -> theirSsh.connect(s.host(), s.port(), "root", theirKey),
                new StepRunner(new SftpUploader()), new SftpUploader(), null, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void aTeammateAddsTheAppAfterConfirmingTheFingerprint() throws Exception {
        serverConfiguration();
        LocalRegistry theirs = new LocalRegistry(dir.resolve("their-apps.json"));
        HostKeyStore theirKeys = new HostKeyStore(dir.resolve("their_known_hosts"));
        AppService service = teammate(theirs, theirKeys, key);
        ServerInfo typed = new ServerInfo("localhost", server.port(), null, false);

        co.tano.tanoops.ssh.HostKeyException unknown = assertThrows(co.tano.tanoops.ssh.HostKeyException.class,
                () -> service.addExisting(typed, theirKeys));
        assertEquals(HostKeyStore.Status.UNKNOWN, unknown.status());
        assertTrue(theirs.list().isEmpty());

        theirKeys.trust("localhost", server.port(), unknown.presentedFingerprint());
        LocalRegistry.Entry added = service.addExisting(typed, theirKeys);
        assertEquals(APP, added.app());
        assertEquals(new ServerInfo("localhost", server.port(), unknown.presentedFingerprint(), true), added.server());
        assertEquals(List.of(added), theirs.list());
        assertTrue(ran.isEmpty(), "read over SFTP only, nothing run: " + ran);
        assertFalse(Files.readString(dir.resolve("their-apps.json")).contains("prod-secret"));

        // Adding it again refreshes it and keeps when it was first added.
        Files.writeString(root.resolve("etc/tanoops/test.conf"),
                co.tano.tanoops.deploy.DeployPlan.envConfig(TEST).replace("develop", "next"));
        LocalRegistry.Entry again = service.addExisting(typed, theirKeys);
        assertEquals("next", again.app().environment("test").orElseThrow().branch());
        assertEquals(added.added(), again.added());
    }

    @Test
    void aKeyTheServerDoesNotKnowIsExplained() throws Exception {
        serverConfiguration();
        HostKeyStore theirKeys = new HostKeyStore(dir.resolve("their_known_hosts"));
        theirKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        KeyPair stranger = new KeyService(Keychain.inMemory()).loadOrCreate("tanoops-bob");
        AppService service = teammate(new LocalRegistry(dir.resolve("their-apps.json")), theirKeys, stranger);
        AppService.KeyNotAcceptedException e = assertThrows(AppService.KeyNotAcceptedException.class,
                () -> service.addExisting(new ServerInfo("localhost", server.port(), null, false), theirKeys));
        assertTrue(e.getMessage().contains("Team access"), e.getMessage());
    }

    @Test
    void aServerWithoutTanoOpsOrWithAnAppOfTheSameNameIsRefused() throws Exception {
        HostKeyStore theirKeys = new HostKeyStore(dir.resolve("their_known_hosts"));
        theirKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        LocalRegistry theirs = new LocalRegistry(dir.resolve("their-apps.json"));
        AppService service = teammate(theirs, theirKeys, key);
        ServerInfo typed = new ServerInfo("localhost", server.port(), null, false);

        IOException none = assertThrows(IOException.class, () -> service.addExisting(typed, theirKeys));
        assertTrue(none.getMessage().contains("No TanoOps app"), none.getMessage());

        serverConfiguration();
        theirs.put(new LocalRegistry.Entry(APP, ServerInfo.of("10.0.0.9"), NOW.toString()));
        IllegalArgumentException clash = assertThrows(IllegalArgumentException.class,
                () -> service.addExisting(typed, theirKeys));
        assertTrue(clash.getMessage().contains("10.0.0.9"), clash.getMessage());
    }

    // ---- Team access -----------------------------------------------------------------

    @Test
    void teamKeysAreListedAddedAndRemovedWithSafeguards() throws Exception {
        String own = KeyService.authorizedKeysLine(key.getPublic(), "tanoops-alice");
        String bob = KeyService.authorizedKeysLine(
                new KeyService(Keychain.inMemory()).loadOrCreate("b").getPublic(), "tanoops-bob");
        server.onScript((script, args, out) -> {
            ran.add("script " + args);
            if (args.equals(List.of("list"))) {
                out.println("KEY " + own);
                out.println("KEY " + bob);
                return 0;
            }
            return args.get(0).equals("remove") && args.get(1).equals(bob) && portsExit != 0 ? 3 : 0;
        });

        List<co.tano.tanoops.deploy.TeamKeys.Key> keys = service.teamKeys(entry);
        assertEquals(List.of("tanoops-alice", "tanoops-bob"),
                keys.stream().map(co.tano.tanoops.deploy.TeamKeys.Key::comment).toList());

        assertThrows(IllegalArgumentException.class, () -> service.addTeamKey(entry, bob, "dem", log::add));
        assertThrows(IllegalArgumentException.class, () -> service.addTeamKey(entry, "not a key", "demo", log::add));
        assertEquals(List.of("script [list]"), ran, "refused before connecting");
        service.addTeamKey(entry, "  " + bob + "\n", " demo ", log::add);
        assertEquals("script [add, " + bob + "]", ran.get(ran.size() - 1));

        IllegalArgumentException self = assertThrows(IllegalArgumentException.class,
                () -> service.removeTeamKey(entry, keys.get(0), own, log::add));
        assertTrue(self.getMessage().contains("your own key"), self.getMessage());
        service.removeTeamKey(entry, keys.get(1), own, log::add);
        assertEquals("script [remove, " + bob + "]", ran.get(ran.size() - 1));

        portsExit = 1; // the fake answers "last key"
        IOException last = assertThrows(IOException.class,
                () -> service.removeTeamKey(entry, keys.get(1), own, log::add));
        assertTrue(last.getMessage().contains("only key"), last.getMessage());
    }
}
