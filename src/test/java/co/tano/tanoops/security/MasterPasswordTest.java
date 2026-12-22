package co.tano.tanoops.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Argon2id master password: set, verify, clear; only a hash is stored.
 */
class MasterPasswordTest {

    /** Cheap cost so tests are fast; the format is the same. */
    private static final MasterPassword.Cost FAST = new MasterPassword.Cost(1024, 1, 1);

    @TempDir
    Path dir;

    private MasterPassword master() {
        return new MasterPassword(dir.resolve("master-password"), FAST);
    }

    @Test
    void setVerifyClear() throws IOException {
        MasterPassword master = master();
        assertFalse(master.isSet());
        assertFalse(master.verify("anything".toCharArray()));

        master.set("correct horse".toCharArray());
        assertTrue(master.isSet());
        assertTrue(master.verify("correct horse".toCharArray()));
        assertFalse(master.verify("correct horsE".toCharArray()));
        assertTrue(master().verify("correct horse".toCharArray()), "survives an app restart");

        master.clear();
        assertFalse(master.isSet());
    }

    @Test
    void storesOnlyAnArgon2idHashOwnerOnly() throws IOException {
        Path file = dir.resolve("master-password");
        master().set("correct horse".toCharArray());
        String stored = Files.readString(file).trim();
        assertTrue(stored.startsWith("$argon2id$v=19$m=1024,t=1,p=1$"), stored);
        assertFalse(stored.contains("correct"));
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
    }

    @Test
    void samePasswordGetsADifferentSaltEachTime() throws IOException {
        Path file = dir.resolve("master-password");
        master().set("correct horse".toCharArray());
        String first = Files.readString(file);
        master().set("correct horse".toCharArray());
        assertNotEquals(first, Files.readString(file));
    }

    @Test
    void verifiesWithTheCostStoredInTheFile() throws IOException {
        master().set("correct horse".toCharArray());
        MasterPassword stronger = new MasterPassword(dir.resolve("master-password"), MasterPassword.Cost.DEFAULT);
        assertTrue(stronger.verify("correct horse".toCharArray()));
    }

    @Test
    void knownArgon2idVector() throws IOException {
        // From: echo -n password | argon2 somesalt -id -t 2 -m 16 -p 1 -l 32 -e  (reference implementation)
        Files.writeString(dir.resolve("master-password"),
                "$argon2id$v=19$m=65536,t=2,p=1$c29tZXNhbHQ$CTFhFdXPJO1aFaMaO6Mm5c8y7cJHAph8ArZWb2GRPPc\n");
        assertTrue(master().verify("password".toCharArray()));
        assertFalse(master().verify("Password".toCharArray()));
    }

    @Test
    void rejectsShortPasswordsAndDamagedFiles() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> master().set("short".toCharArray()));
        Files.writeString(dir.resolve("master-password"), "garbage");
        assertThrows(IOException.class, () -> master().verify("whatever1".toCharArray()));
        Files.writeString(dir.resolve("master-password"), "$argon2id$v=19$m=99999999,t=2,p=1$c29tZXNhbHQ$AAAA");
        assertThrows(IOException.class, () -> master().verify("whatever1".toCharArray()));
    }
}
