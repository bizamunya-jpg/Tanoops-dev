package co.tano.tanoops.service;

import co.tano.tanoops.Posix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.deploy.DeployPlan;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.ssh.TestSshServer;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wizard pages Deploy and Watcher against the in-process SSH/SFTP server.
 */
class DeployServiceTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample tanoops-deploy@vps";
    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST));

    @TempDir
    Path dir;

    private Path root;
    private TestSshServer server;
    private SshService ssh;
    private SshConnection connection;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<String> ran = new CopyOnWriteArrayList<>();
    private final List<String> registered = new CopyOnWriteArrayList<>();
    private volatile int portsExit;
    private volatile int deployExit;
    private volatile String deployOutput = "RESULT deployed " + SHA + " healthy";
    private volatile boolean signedIn = true;

    private DeployService service;

    @BeforeEach
    void start() throws Exception {
        Posix.assumeFileModes(dir); // uploads check their mode
        root = dir.resolve("server");
        for (String d : List.of("opt/tanoops", "etc/tanoops/nginx", "apps/demo/test", "etc/systemd/system")) {
            Files.createDirectories(root.resolve(d));
        }
        KeyService keys = new KeyService(Keychain.inMemory());
        KeyPair key = keys.loadOrCreate("tanoops-alice");
        server = new TestSshServer(key, root);
        server.onScript((script, args, out) -> {
            String name = nameOf(script);
            ran.add(name + " " + args);
            return switch (name) {
                case "deploy-key.sh" -> {
                    out.println("Creating the server's read-only GitHub key");
                    out.println("DEPLOY_KEY " + KEY);
                    yield 0;
                }
                case "ports-free.sh" -> {
                    out.println(portsExit == 0 ? "Port 3200 is free" : "Port 3200 is already used by node.");
                    yield portsExit;
                }
                default -> 0;
            };
        });
        server.onCommand((command, out) -> {
            ran.add(command);
            if (command.contains("/opt/tanoops/deploy.sh")) {
                out.println("Building (low priority)");
                out.println(deployOutput);
                return deployExit;
            }
            return command.startsWith("mkdir ") || command.startsWith("chown ") || command.startsWith("systemctl ")
                    || command.startsWith("certbot ") || command.startsWith("grep ") ? 0 : null;
        });

        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        connection = ssh.connect("localhost", server.port(), "root", key);
        service = new DeployService(new StepRunner(new SftpUploader()), (repo, title, publicKey) -> {
            if (!signedIn) {
                throw new DeployService.NotSignedInException();
            }
            registered.add(repo + " | " + title + " | " + publicKey);
            return true;
        });
    }

    @AfterEach
    void stop() throws IOException {
        if (server == null) {
            return; // skipped
        }
        connection.close();
        ssh.close();
        server.close();
    }

    private static String nameOf(String script) {
        for (String name : List.of("deploy-key.sh", "ports-free.sh", "setup-env.sh", "nginx-site.sh")) {
            if (script.equals(Resources.script(name))) {
                return name;
            }
        }
        return "unknown script";
    }

    @Test
    void prepareServerInstallsToolsAndRegistersTheKey() throws Exception {
        String key = service.prepareServer(connection, APP, "203.0.113.7", false, log::add);
        assertEquals(KEY, key);
        assertEquals(List.of("tano/demo | TanoOps 203.0.113.7 | " + KEY), registered);
        assertEquals(Resources.script("deploy.sh"), Files.readString(root.resolve("opt/tanoops/deploy.sh")));
        assertEquals("rwxr-xr-x", PosixFilePermissions.toString(
                Files.getPosixFilePermissions(root.resolve("opt/tanoops/deploy.sh"))));
        assertTrue(Files.readString(root.resolve("etc/tanoops/app.conf")).contains("REPO=tano/demo\n"));
        assertTrue(log.contains("── Create the server's read-only GitHub key"));
    }

    @Test
    void withoutSignInThePersonAddsTheKeyByHand() throws Exception {
        signedIn = false;
        DeployService.DeployKeyNeededException e = assertThrows(DeployService.DeployKeyNeededException.class,
                () -> service.prepareServer(connection, APP, "vps", false, log::add));
        assertEquals(KEY, e.publicKeyLine());
        assertEquals("https://github.com/tano/demo/settings/keys/new", e.settingsUrl());

        assertEquals(KEY, service.prepareServer(connection, APP, "vps", true, log::add));
        assertTrue(registered.isEmpty());
    }

    @Test
    void deployUploadsEnvAndReturnsTheResult() throws Exception {
        DeployRecord record = service.deploy(connection, APP, TEST, Map.of("SECRET_KEY", "hunter2"), log::add);
        assertEquals(DeployRecord.Result.DEPLOYED, record.result());
        assertEquals(SHA, record.commit());

        Path env = root.resolve("apps/demo/test/.env");
        assertTrue(Files.readString(env).contains("SECRET_KEY=hunter2\n"));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(env)));
        assertTrue(Files.readString(root.resolve("etc/tanoops/test.conf")).contains("BRANCH=develop\n"));
        assertTrue(Files.readString(root.resolve("etc/tanoops/nginx/demo-test.conf")).contains("server_name test.demo.io;"));

        assertEquals(List.of(
                "ports-free.sh [demo-test, 3200, 8200]",
                "setup-env.sh [test]",
                "chown deploy:deploy '/apps/demo/test/.env' && chmod 600 '/apps/demo/test/.env'",
                "nginx-site.sh [demo-test]",
                "sudo -n -u deploy -H /opt/tanoops/deploy.sh 'test' --force"), ran);
        assertFalse(String.join("\n", log).contains("hunter2"), "secrets never reach the log");
        assertFalse(String.join("\n", server.commands()).contains("hunter2"), "nor a command line");
    }

    @Test
    void busyPortsStopBeforeCloning() {
        portsExit = 1;
        IOException e = assertThrows(IOException.class,
                () -> service.deploy(connection, APP, TEST, Map.of(), log::add));
        assertTrue(e.getMessage().contains("Choose other ports for test"), e.getMessage());
        assertEquals(List.of("ports-free.sh [demo-test, 3200, 8200]"), ran);
    }

    @Test
    void failedDeployCarriesTheResult() {
        deployExit = DeployPlan.EXIT_FAILED;
        deployOutput = "RESULT failed " + SHA + " not healthy; returned to abcdef0";
        DeployService.DeployFailedException e = assertThrows(DeployService.DeployFailedException.class,
                () -> service.redeploy(connection, TEST, log::add));
        assertEquals(1, e.exitCode());
        assertTrue(e.getMessage().contains("not healthy; returned to abcdef0"), e.getMessage());
        assertEquals(DeployRecord.Result.FAILED, e.record().orElseThrow().result());
    }

    @Test
    void pausedDeployExplainsWhatToDo() {
        deployExit = DeployPlan.EXIT_PAUSED;
        deployOutput = "Deploys of test are paused";
        DeployService.DeployFailedException e = assertThrows(DeployService.DeployFailedException.class,
                () -> service.redeploy(connection, TEST, log::add));
        assertTrue(e.getMessage().contains("edited on the server"));
        assertTrue(e.record().isEmpty());
    }

    @Test
    void rollbackOfProductionNeedsTheAppName() throws Exception {
        Environment prod = new Environment("prod", "main", "demo.io", "api.demo.io", Ports.defaultFor("prod"));
        AppConfig app = new AppConfig("demo", "tano/demo", "/health", List.of(TEST, prod));
        assertThrows(IllegalArgumentException.class,
                () -> service.rollback(connection, app, prod, SHA, "wrong", log::add));
        assertTrue(ran.isEmpty());

        deployOutput = "RESULT rollback " + SHA + " healthy";
        DeployRecord r = service.rollback(connection, app, prod, SHA, "demo", log::add);
        assertEquals(DeployRecord.Result.ROLLBACK, r.result());
        assertEquals(List.of("sudo -n -u deploy -H /opt/tanoops/deploy.sh 'prod' --to " + SHA), ran);
    }

    @Test
    void watcherAndHttps() throws Exception {
        service.installWatcher(connection, log::add);
        assertTrue(Files.readString(root.resolve("etc/systemd/system/tanoops-watcher.service")).contains("User=deploy"));
        assertTrue(ran.getLast().startsWith("systemctl daemon-reload"));

        service.enableHttps(connection, APP, TEST, null, log::add);
        assertTrue(ran.getLast().startsWith("certbot --nginx"));
    }
}
