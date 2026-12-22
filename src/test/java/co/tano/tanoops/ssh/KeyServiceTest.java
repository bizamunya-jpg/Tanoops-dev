package co.tano.tanoops.ssh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.security.Keychain.KeychainException;
import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The personal ed25519 key: created once, kept in the keychain, works for SSH login.
 */
class KeyServiceTest {

    @TempDir
    Path dir;

    @Test
    void createsOnceThenLoadsTheSameKey() throws Exception {
        Keychain keychain = Keychain.inMemory();
        KeyPair first = new KeyService(keychain).loadOrCreate("tanoops-alice");
        assertEquals(KeyPairProvider.SSH_ED25519, KeyUtils.getKeyType(first));

        String stored = keychain.read(Keychain.SSH_PRIVATE_KEY).orElseThrow();
        assertTrue(stored.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"), stored);

        // A fresh app start reads it back from the keychain.
        KeyPair again = new KeyService(keychain).loadOrCreate("ignored");
        assertTrue(KeyUtils.compareKeyPairs(first, again));
    }

    @Test
    void deleteThenCreateGivesANewKey() throws Exception {
        Keychain keychain = Keychain.inMemory();
        KeyService keys = new KeyService(keychain);
        KeyPair first = keys.loadOrCreate("tanoops-alice");
        keys.delete();
        assertTrue(keychain.read(Keychain.SSH_PRIVATE_KEY).isEmpty());
        assertNotEquals(KeyService.fingerprint(first.getPublic()),
                KeyService.fingerprint(keys.loadOrCreate("tanoops-alice").getPublic()));
    }

    @Test
    void unreadableKeychainIsAnErrorNotANewKey() {
        Keychain broken = new Keychain(new Keychain.Store() {
            @Override
            public String get(String account) throws KeychainException {
                throw new KeychainException("locked", null);
            }

            @Override
            public void put(String account, String secret) {
                throw new AssertionError("must not overwrite the stored key");
            }

            @Override
            public void delete(String account) {
            }
        });
        assertThrows(KeychainException.class, () -> new KeyService(broken).loadOrCreate("tanoops-alice"));
    }

    @Test
    void corruptStoredKeyIsReported() throws Exception {
        Keychain keychain = Keychain.inMemory();
        keychain.save(Keychain.SSH_PRIVATE_KEY, "not a key");
        assertThrows(IOException.class, () -> new KeyService(keychain).loadOrCreate("tanoops-alice"));
        assertEquals("not a key", keychain.read(Keychain.SSH_PRIVATE_KEY).orElseThrow());
    }

    @Test
    void authorizedKeysLine() throws Exception {
        KeyPair key = KeyService.generate();
        String line = KeyService.authorizedKeysLine(key.getPublic(), "tanoops-alice");
        assertTrue(line.matches("ssh-ed25519 [A-Za-z0-9+/]+=* tanoops-alice"), line);
        assertThrows(IllegalArgumentException.class,
                () -> KeyService.authorizedKeysLine(key.getPublic(), "two words"));
        assertThrows(IllegalArgumentException.class,
                () -> KeyService.authorizedKeysLine(key.getPublic(), "x\nssh-rsa AAAA evil"));
    }

    @Test
    void storedKeyLogsInOverSsh() throws Exception {
        Keychain keychain = Keychain.inMemory();
        new KeyService(keychain).loadOrCreate("tanoops-alice");
        KeyPair loaded = new KeyService(keychain).loadOrCreate("tanoops-alice");

        try (TestSshServer server = new TestSshServer(loaded)) {
            HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
            hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
            try (SshService ssh = new SshService(hostKeys);
                    SshConnection c = ssh.connect("localhost", server.port(), TestSshServer.USER, loaded)) {
                assertEquals(0, c.run("echo hi", line -> { }, Duration.ofSeconds(10)));
            }
        }
    }
}
