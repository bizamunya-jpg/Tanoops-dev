package co.tano.tanoops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Checks generated commands with {@code bash -n} (skipped where bash is missing). */
public final class BashSyntax {

    private BashSyntax() {
    }

    public static boolean available() {
        try {
            return new ProcessBuilder("bash", "-c", "true").start().waitFor(10, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    /** Fails if {@code command} is not valid bash. Does nothing without bash. */
    public static void assertValid(String command) throws Exception {
        if (!available()) {
            return;
        }
        Process p = new ProcessBuilder("bash", "-n", "-c", command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), "bash -n refused: " + command + "\n" + out);
    }
}
