package co.tano.tanoops.ssh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.tano.tanoops.deploy.Step;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Uploads arrive with mode 600; secrets never in commands.
 */
class SftpUploadTest {

    private static final String SECRET = "DB_PASSWORD=correct-horse-battery-staple\nAPI_KEY=abc123\n";

    @TempDir
    Path dir;

    private Path root;
    private TestSshServer server;
    private SshService ssh;
    private SshConnection connection;
    private final SftpUploader uploader = new SftpUploader();

    @BeforeEach
    void start() throws IOException {
        assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "file modes need a POSIX file system");
        root = Files.createDirectories(dir.resolve("server"));
        Files.createDirectories(root.resolve("apps/demo/test"));
        server = new TestSshServer(null, root);
        HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
        hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
        ssh = new SshService(hostKeys);
        connection = ssh.connect("localhost", server.port(), TestSshServer.USER,
                TestSshServer.PASSWORD.toCharArray());
    }

    @AfterEach
    void stop() throws IOException {
        if (connection != null) {
            connection.close();
            ssh.close();
            server.close();
        }
    }

    private static String mode(Path file) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    @Test
    void envFileArrivesWithMode600AndNoCommandIsRun() throws IOException {
        uploader.upload(connection, new Step.Upload("Write .env", "/apps/demo/test/.env",
                SECRET.getBytes(StandardCharsets.UTF_8), 0600));

        Path env = root.resolve("apps/demo/test/.env");
        assertEquals(SECRET, Files.readString(env));
        assertEquals("rw-------", mode(env));
        assertEquals(0, server.commands().size(), "an upload must not run any command");
    }

    @Test
    void replacesExistingFileAndFixesItsMode() throws IOException {
        Path env = root.resolve("apps/demo/test/.env");
        Files.writeString(env, "OLD=1\n");
        Files.setPosixFilePermissions(env, PosixFilePermissions.fromString("rw-r--r--"));

        uploader.upload(connection, "/apps/demo/test/.env", SECRET.getBytes(StandardCharsets.UTF_8), 0600);

        assertEquals(SECRET, Files.readString(env));
        assertEquals("rw-------", mode(env));
    }

    @Test
    void largeFileArrivesIntactAndNoTemporaryFileIsLeft() throws IOException {
        byte[] content = new byte[300_000];
        new Random(42).nextBytes(content);

        uploader.upload(connection, "/apps/demo/test/blob.bin", content, 0644);

        Path folder = root.resolve("apps/demo/test");
        assertArrayEquals(content, Files.readAllBytes(folder.resolve("blob.bin")));
        assertEquals("rw-r--r--", mode(folder.resolve("blob.bin")));
        try (Stream<Path> files = Files.list(folder)) {
            assertFalse(files.anyMatch(f -> f.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void missingFolderFailsAndLeavesNothingBehind() throws IOException {
        assertThrows(IOException.class, () ->
                uploader.upload(connection, "/apps/nope/.env", SECRET.getBytes(StandardCharsets.UTF_8), 0600));
        assertFalse(Files.exists(root.resolve("apps/nope")));
    }

    @Test
    void rejectsBadPathsAndModes() {
        byte[] content = {1};
        for (String bad : new String[] {"relative/.env", "/apps/../etc/passwd", "/apps/x/", "/apps/a\nb", "/a/./b"}) {
            assertThrows(IllegalArgumentException.class, () -> uploader.upload(connection, bad, content, 0600), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> uploader.upload(connection, "/apps/x", content, 010000));
        assertThrows(IllegalArgumentException.class, () -> uploader.upload(connection, "/apps/x", content, -1));
    }

    @Test
    void readsAFileBackWithoutAnyCommand() throws IOException {
        Files.writeString(root.resolve("apps/demo/test/.env"), SECRET);
        byte[] bytes = uploader.read(connection, "/apps/demo/test/.env", 1024).orElseThrow();
        assertEquals(SECRET, new String(bytes, StandardCharsets.UTF_8));
        assertTrue(server.commands().isEmpty(), "nothing but SFTP: " + server.commands());
    }

    @Test
    void aMissingFileIsEmptyAndATooLargeOneIsRefused() throws IOException {
        assertTrue(uploader.read(connection, "/apps/demo/test/none", 1024).isEmpty());
        Files.writeString(root.resolve("apps/demo/test/big"), "x".repeat(2000));
        IOException e = assertThrows(IOException.class,
                () -> uploader.read(connection, "/apps/demo/test/big", 1024));
        assertTrue(e.getMessage().contains("larger than 1024"), e.getMessage());
    }
}
