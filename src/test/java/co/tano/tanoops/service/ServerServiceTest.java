package co.tano.tanoops.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.deploy.ServerCheck;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.HostKeyException;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.SshService;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.ssh.TestSshServer;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wizard pages Server, Check and Prepare against an in-process SSH server that plays bash.
 */
class ServerServiceTest {

    @TempDir
    Path dir;

    private TestSshServer server;
    private SshService ssh;
    private HostKeyStore hostKeys;
    private ServerService service;
    private ServerInfo info;
    private final List<String> log = new CopyOnWriteArrayList<>();
    /** Scripts the fake server received, by name, with their arguments. */
    private final List<String> ran = new CopyOnWriteArrayList<>();
    private volatile int prepareExit;

    @BeforeEach
    void start() throws Exception {
        Keychain keychain = Keychain.inMemory();
        KeyService keys = new KeyService(keychain);
        KeyPair key = keys.loadOrCreate("tanoops-alice");
        server = new TestSshServer(key);
        server.onScript((script, args, out) -> {
            String name = nameOf(script);
            ran.add(name + " " + args);
            switch (name) {
                case "check-server.sh" -> {
                    out.println("CHECK ok os Ubuntu 24.04.1 LTS");
                    out.println("CHECK ok sudo Running with administrator rights");
                    out.println("CHECK install docker Docker");
                    out.println("CHECK ok disk 40 GB free on /");
                    return 0;
                }
                case "prepare-server.sh" -> {
                    out.println("==> Installing");
                    return prepareExit;
                }
                default -> {
                    out.println("==> " + name);
                    return 0;
                }
            }
        });
        hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        ssh = new SshService(hostKeys);
        service = new ServerService(ssh, hostKeys, new StepRunner(new SftpUploader()), keys, () -> "tanoops-alice");
        info = new ServerInfo("localhost", server.port(), null, false);
    }

    @AfterEach
    void stop() throws IOException {
        ssh.close();
        server.close();
    }

    private static String nameOf(String script) {
        for (String name : List.of("check-server.sh", "prepare-server.sh", "disable-password-login.sh")) {
            if (script.equals(Resources.script(name))) {
                return name;
            }
        }
        return "unknown script";
    }

    private SshConnection firstLogin() throws IOException {
        HostKeyException unknown = assertThrows(HostKeyException.class,
                () -> service.connectWithPassword(info, TestSshServer.PASSWORD.toCharArray()));
        service.trust(info, unknown.presentedFingerprint());
        return service.connectWithPassword(info, TestSshServer.PASSWORD.toCharArray());
    }

    @Test
    void checkReturnsTheParsedReport() throws IOException {
        try (SshConnection c = firstLogin()) {
            ServerCheck.Report report = service.check(c, log::add);
            assertFalse(report.blocked());
            assertEquals("docker", report.withStatus(ServerCheck.Status.INSTALL).getFirst().id());
        }
        assertEquals(List.of("check-server.sh []"), ran);
        assertTrue(log.contains("CHECK ok os Ubuntu 24.04.1 LTS"));
        assertEquals("── Check the server (read-only)", log.getFirst());
    }

    @Test
    void prepareInstallsKeyThenTurnsOffPasswordsOverTheKeyLogin() throws IOException {
        ServerInfo prepared;
        try (SshConnection c = firstLogin()) {
            prepared = service.prepare(c, info, log::add);
        }
        assertTrue(prepared.prepared());
        assertTrue(prepared.fingerprint().startsWith("SHA256:"));

        assertEquals(2, ran.size());
        assertTrue(ran.get(0).matches("prepare-server.sh \\[ssh-ed25519 \\S+ tanoops-alice]"), ran.get(0));
        assertEquals("disable-password-login.sh []", ran.get(1));
        // The script runs as root, so no sudo; and the lockdown happens over a key login.
        assertEquals(List.of("password: bash -s -- '" + ran.get(0).substring(19, ran.get(0).length() - 1) + "'",
                "key: bash -s --"), server.execLog());
    }

    @Test
    void unsuitableServerStopsBeforeAnything() throws IOException {
        prepareExit = 2;
        try (SshConnection c = firstLogin()) {
            assertThrows(ServerService.ServerNotSuitableException.class, () -> service.prepare(c, info, log::add));
        }
        assertEquals(1, ran.size(), "password login must stay on");
    }

    @Test
    void failedPrepareNeverTurnsOffPasswords() throws IOException {
        prepareExit = 1;
        try (SshConnection c = firstLogin()) {
            IOException e = assertThrows(IOException.class, () -> service.prepare(c, info, log::add));
            assertFalse(e instanceof ServerService.ServerNotSuitableException);
            assertTrue(e.getMessage().contains("safe to try again"));
        }
        assertEquals(1, ran.size());
    }

    @Test
    void incompleteCheckIsAnError() throws IOException {
        server.onScript((script, args, out) -> {
            out.println("CHECK ok os Ubuntu 24.04.1 LTS");
            return 0;
        });
        try (SshConnection c = firstLogin()) {
            assertThrows(IOException.class, () -> service.check(c, log::add));
        }
    }
}
