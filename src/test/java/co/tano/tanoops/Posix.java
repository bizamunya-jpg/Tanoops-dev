package co.tano.tanoops;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;

/** File modes (600, 755) exist only on POSIX file systems: not on Windows. */
public final class Posix {

    private Posix() {
    }

    public static boolean supported(Path dir) {
        return dir.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    /** Skips the test where file modes cannot be set or checked. */
    public static void assumeFileModes(Path dir) {
        assumeTrue(supported(dir), "file modes need a POSIX file system");
    }
}
