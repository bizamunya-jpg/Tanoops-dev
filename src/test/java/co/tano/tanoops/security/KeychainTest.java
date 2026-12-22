package co.tano.tanoops.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Keychain behaviour, without touching the real OS keychain.
 */
class KeychainTest {

    @Test
    void savesReadsAndDeletes() throws Exception {
        Keychain keychain = Keychain.inMemory();
        assertEquals(Optional.empty(), keychain.read(Keychain.GITHUB_TOKEN));
        keychain.save(Keychain.GITHUB_TOKEN, "gho_abc");
        assertEquals(Optional.of("gho_abc"), keychain.read(Keychain.GITHUB_TOKEN));
        keychain.delete(Keychain.GITHUB_TOKEN);
        assertEquals(Optional.empty(), keychain.read(Keychain.GITHUB_TOKEN));
        keychain.delete(Keychain.GITHUB_TOKEN); // deleting twice is fine
    }

    @Test
    void refusesEmptySecrets() {
        Keychain keychain = Keychain.inMemory();
        assertThrows(IllegalArgumentException.class, () -> keychain.save(Keychain.GITHUB_TOKEN, ""));
        assertThrows(IllegalArgumentException.class, () -> keychain.save(Keychain.GITHUB_TOKEN, null));
    }

    @Test
    void onlyKnownMessagesMeanNotFound() {
        assertTrue(Keychain.isNotFound("No stored credentials match TanoOps account: github-token"));
        assertTrue(Keychain.isNotFound("Password not Found"));
        assertTrue(Keychain.isNotFound("Password is not in wallet"));
        assertTrue(Keychain.isNotFound("Error code 1168"));
        assertFalse(Keychain.isNotFound("Failed to get credential. User interaction is not allowed."));
        assertFalse(Keychain.isNotFound("Error code 5"));
        assertFalse(Keychain.isNotFound("Error connecting to dbus"));
        assertFalse(Keychain.isNotFound(null));
    }
}
