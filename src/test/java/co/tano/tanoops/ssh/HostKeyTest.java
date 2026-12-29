package co.tano.tanoops.ssh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Optional;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A changed server key is refused.
 */
class HostKeyTest {

    @TempDir
    Path dir;

    private static String someOtherFingerprint() throws GeneralSecurityException {
        return HostKeyStore.fingerprint(KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256).getPublic());
    }

    @Test
    void unknownServerIsRefusedWithItsFingerprintThenAcceptedOnceTrusted() throws IOException {
        Path file = dir.resolve("known_hosts");
        try (TestSshServer server = new TestSshServer(null)) {
            HostKeyStore store = new HostKeyStore(file);
            String fingerprint = HostKeyStore.fingerprint(server.hostKey());
            try (SshService ssh = new SshService(store)) {
                HostKeyException e = assertThrows(HostKeyException.class, () -> ssh.connect("localhost",
                        server.port(), TestSshServer.USER, TestSshServer.PASSWORD.toCharArray()));
                assertEquals(HostKeyStore.Status.UNKNOWN, e.status());
                assertEquals(fingerprint, e.presentedFingerprint());
                assertNull(e.expectedFingerprint());

                store.trust("localhost", server.port(), e.presentedFingerprint());
                ssh.connect("localhost", server.port(), TestSshServer.USER,
                        TestSshServer.PASSWORD.toCharArray()).close();
            }
            // Survives a restart of the app.
            assertEquals(Optional.of(fingerprint), new HostKeyStore(file).fingerprint("LOCALHOST", server.port()));
        }
    }

    @Test
    void changedKeyIsRefused() throws Exception {
        try (TestSshServer server = new TestSshServer(null)) {
            HostKeyStore store = new HostKeyStore(dir.resolve("known_hosts"));
            String old = someOtherFingerprint();
            store.trust("localhost", server.port(), old);
            try (SshService ssh = new SshService(store)) {
                HostKeyException e = assertThrows(HostKeyException.class, () -> ssh.connect("localhost",
                        server.port(), TestSshServer.USER, TestSshServer.PASSWORD.toCharArray()));
                assertEquals(HostKeyStore.Status.CHANGED, e.status());
                assertEquals(old, e.expectedFingerprint());
                assertEquals(HostKeyStore.fingerprint(server.hostKey()), e.presentedFingerprint());
                assertTrue(e.getMessage().contains("CHANGED"));
            }
            // The stored key is never silently replaced.
            assertEquals(Optional.of(old), store.fingerprint("localhost", server.port()));
            String presented = HostKeyStore.fingerprint(server.hostKey());
            assertThrows(IllegalStateException.class, () -> store.trust("localhost", server.port(), presented));
        }
    }

    @Test
    void sameHostOnAnotherPortIsADifferentServer() throws GeneralSecurityException {
        HostKeyStore store = new HostKeyStore(dir.resolve("known_hosts"));
        var key = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256).getPublic();
        store.trust("10.0.0.1", 22, HostKeyStore.fingerprint(key));
        assertEquals(HostKeyStore.Status.TRUSTED, store.check("10.0.0.1", 22, key));
        assertEquals(HostKeyStore.Status.UNKNOWN, store.check("10.0.0.1", 2222, key));
    }

    @Test
    void forgetAllowsTrustingANewKey() throws GeneralSecurityException {
        HostKeyStore store = new HostKeyStore(dir.resolve("known_hosts"));
        store.trust("example.com", 22, someOtherFingerprint());
        store.forget("example.com", 22);
        String fresh = someOtherFingerprint();
        store.trust("example.com", 22, fresh);
        assertEquals(Optional.of(fresh), store.fingerprint("example.com", 22));
    }

    @Test
    void listsTheConfirmedServersAndSurvivesARestart() throws GeneralSecurityException {
        Path file = dir.resolve("known_hosts");
        HostKeyStore store = new HostKeyStore(file);
        String a = someOtherFingerprint();
        String b = someOtherFingerprint();
        store.trust("Example.com", 22, a);
        store.trust("10.0.0.1", 2222, b);
        List<HostKeyStore.Known> expected = List.of(new HostKeyStore.Known("example.com", 22, a),
                new HostKeyStore.Known("10.0.0.1", 2222, b));
        assertEquals(expected, store.list());
        assertEquals(expected, new HostKeyStore(file).list());
        store.forget("example.com", 22);
        assertEquals(List.of(expected.get(1)), new HostKeyStore(file).list());
    }

    @Test
    void rejectsBadInput() {
        HostKeyStore store = new HostKeyStore(dir.resolve("known_hosts"));
        assertThrows(IllegalArgumentException.class, () -> store.trust("host", 22, "MD5:abc"));
        assertThrows(IllegalArgumentException.class, () -> store.trust("bad host", 22, "SHA256:abc"));
        assertThrows(IllegalArgumentException.class, () -> store.trust("host", 0, "SHA256:abc"));
    }

    @Test
    void fileIsOwnerOnly() throws Exception {
        Path file = dir.resolve("sub").resolve("known_hosts");
        new HostKeyStore(file).trust("example.com", 22, someOtherFingerprint());
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
    }
}
