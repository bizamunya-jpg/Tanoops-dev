package co.tano.tanoops.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Loads bundled scripts with Linux line endings.
 */
public final class Resources {

    private Resources() {
    }

    /** Reads {@code /scripts/<name>} from the classpath, normalised to LF line endings. */
    public static String script(String name) {
        try (InputStream in = Resources.class.getResourceAsStream("/scripts/" + name)) {
            if (in == null) {
                throw new IllegalArgumentException("No bundled script: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
