package co.tano.tanoops.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Server addresses, ports and fingerprints are validated.
 */
class ServerInfoTest {

    @Test
    void acceptsIpsAndHostNames() {
        assertEquals("203.0.113.7", ServerInfo.of(" 203.0.113.7 ").host());
        assertEquals("vps.example.com", ServerInfo.of("VPS.Example.com").host());
        assertEquals("localhost", ServerInfo.of("localhost").host());
        assertEquals(22, ServerInfo.of("localhost").port());
    }

    @Test
    void rejectsBadAddresses() {
        for (String bad : new String[] {"", "256.1.1.1", "1.2.3", "host name", "-x.com", "a;reboot", "root@host",
                "host:22"}) {
            assertThrows(IllegalArgumentException.class, () -> ServerInfo.of(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> new ServerInfo("h.com", 0, null, false));
        assertThrows(IllegalArgumentException.class, () -> new ServerInfo("h.com", 22, "MD5:aa", false));
    }

    @Test
    void preparedAndFingerprintCopies() {
        ServerInfo s = ServerInfo.of("h.com").withFingerprint("SHA256:abc+/=").asPrepared();
        assertTrue(s.prepared());
        assertEquals("SHA256:abc+/=", s.fingerprint());
    }
}
