package co.tano.tanoops.scripts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.tano.tanoops.Posix;
import co.tano.tanoops.deploy.TeamKeys;
import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.ssh.KeyService;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** team-keys.sh run locally with bash, against home folders in a temporary directory. */
class TeamKeysScriptTest {

    @TempDir
    Path dir;

    private Path rootKeys;
    private Path deployKeys;
    private String alice;
    private String bob;

    private record Result(int exit, List<String> lines) {
        String text() {
            return String.join("\n", lines);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        Posix.assumeFileModes(dir);
        alice = line("tanoops-alice");
        bob = line("tanoops-bob");
        rootKeys = dir.resolve("root/.ssh/authorized_keys");
        deployKeys = dir.resolve("deploy/.ssh/authorized_keys");
        Files.createDirectories(rootKeys.getParent());
        Files.writeString(rootKeys, "# keys\n" + alice + "\n\n");
    }

    private static String line(String comment) throws Exception {
        return KeyService.authorizedKeysLine(new KeyService(Keychain.inMemory()).loadOrCreate(comment).getPublic(),
                comment);
    }

    private Result run(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("bash", "-s", "--"));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        pb.environment().put("TANOOPS_ROOT_HOME", dir.resolve("root").toString());
        pb.environment().put("TANOOPS_DEPLOY_HOME", dir.resolve("deploy").toString());
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            assumeTrue(false, "needs bash");
            throw e;
        }
        p.getOutputStream().write(Resources.script("team-keys.sh").getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(20, TimeUnit.SECONDS));
        return new Result(p.exitValue(), out.lines().toList());
    }

    private List<String> listed() throws Exception {
        Result r = run("list");
        assertEquals(0, r.exit(), r.text());
        return TeamKeys.parse(r.lines()).stream().map(TeamKeys.Key::comment).toList();
    }

    @Test
    void addListAndRemoveForRootAndDeploy() throws Exception {
        assertEquals(List.of("tanoops-alice"), listed(), "comments and blank lines are not keys");

        Result add = run("add", bob);
        assertEquals(0, add.exit(), add.text());
        assertEquals(0, run("add", bob).exit(), "adding again is harmless");
        assertEquals(List.of("tanoops-alice", "tanoops-bob"), listed());
        assertEquals(List.of(bob), Files.readAllLines(deployKeys), "deploy gets it once");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(deployKeys)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(deployKeys.getParent())));

        Result remove = run("remove", bob);
        assertEquals(0, remove.exit(), remove.text());
        assertEquals(List.of("tanoops-alice"), listed());
        assertFalse(Files.readString(deployKeys).contains("tanoops-bob"));
        assertTrue(Files.readString(rootKeys).contains("# keys"), "the rest of the file is kept");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(rootKeys)));
    }

    @Test
    void theLastRootKeyIsNeverRemoved() throws Exception {
        Result r = run("remove", alice);
        assertEquals(TeamKeys.EXIT_LAST_KEY, r.exit(), r.text());
        assertTrue(Files.readString(rootKeys).contains(alice));
    }

    @Test
    void badKeysAndUsageAreRefused() throws Exception {
        assertEquals(TeamKeys.EXIT_BAD_KEY, run("add", "ssh-ed25519 AAAA bob;touch x").exit());
        assertEquals(TeamKeys.EXIT_BAD_KEY, run("add", bob + "\n" + alice).exit());
        assertEquals(2, run().exit());
        assertEquals(2, run("delete-all").exit());
        assertEquals(2, run("add").exit());
        assertFalse(Files.exists(deployKeys));
    }
}
