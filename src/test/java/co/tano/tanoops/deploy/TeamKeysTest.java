package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.KeyService;
import java.security.KeyPair;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Team access keys: what is accepted, how the server's list is read. */
class TeamKeysTest {

    private static KeyPair key(String comment) throws Exception {
        return new KeyService(Keychain.inMemory()).loadOrCreate(comment);
    }

    @Test
    void aCopiedTanoOpsKeyIsAcceptedEvenWithStraySpaces() throws Exception {
        String line = KeyService.authorizedKeysLine(key("x").getPublic(), "tanoops-bob");
        assertEquals(Optional.of(line), TeamKeys.normalize("  " + line.replace(" ", "   ") + "\n"));
        Step.Script add = TeamKeys.add(line);
        assertEquals(List.of("add", line), add.args());
        assertTrue(add.label().contains("tanoops-bob"), add.label());
    }

    @Test
    void anythingElseIsRefused() throws Exception {
        String line = KeyService.authorizedKeysLine(key("x").getPublic(), "tanoops-bob");
        String blob = line.split(" ")[1];
        for (String bad : List.of("", "ssh-ed25519 " + blob, line + " extra", line + "\n" + line,
                "ssh-rsa " + blob + " bob", "ssh-ed25519 AAAA bob", "ssh-ed25519 " + blob + " bob;rm",
                "ssh-ed25519 " + blob.substring(0, 20) + " bob", "command=\"x\" " + line)) {
            assertEquals(Optional.empty(), TeamKeys.normalize(bad), bad);
        }
        assertEquals(Optional.empty(), TeamKeys.normalize(null));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> TeamKeys.add("hello"));
        assertTrue(e.getMessage().contains("Settings"), e.getMessage());
    }

    @Test
    void theServerListIsReadWithFingerprintsLikeSshKeygen() throws Exception {
        KeyPair alice = key("a");
        KeyPair bob = key("b");
        String aliceLine = KeyService.authorizedKeysLine(alice.getPublic(), "tanoops-alice");
        String bobLine = KeyService.authorizedKeysLine(bob.getPublic(), "tanoops-bob");
        List<TeamKeys.Key> keys = TeamKeys.parse(List.of("==> noise", "KEY " + aliceLine,
                "KEY from=\"10.0.0.1\" " + bobLine, "KEY ssh-rsa AAAAB3NzaC1yc2E=", "KEY garbage"));
        assertEquals(3, keys.size());
        assertEquals(new TeamKeys.Key(aliceLine, "ssh-ed25519", "tanoops-alice",
                KeyService.fingerprint(alice.getPublic())), keys.get(0));
        assertEquals("tanoops-bob", keys.get(1).comment());
        assertEquals(KeyService.fingerprint(bob.getPublic()), keys.get(1).fingerprint());
        assertEquals("", keys.get(2).comment());
        assertEquals("ssh-rsa", keys.get(2).type());

        assertTrue(TeamKeys.sameKey(keys.get(1).line(), bobLine.replace("tanoops-bob", "other-name")));
        assertFalse(TeamKeys.sameKey(aliceLine, bobLine));
        assertFalse(TeamKeys.sameKey(aliceLine, null));
        assertEquals(List.of("remove", keys.get(1).line()), TeamKeys.remove(keys.get(1)).args());
    }
}
