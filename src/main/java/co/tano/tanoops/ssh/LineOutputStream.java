package co.tano.tanoops.ssh;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Turns command output into lines, masks secrets, and delivers them in batches.
 */
public final class LineOutputStream extends OutputStream {

    private final Consumer<String> onLine;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public LineOutputStream(Consumer<String> onLine) {
        this.onLine = onLine;
    }

    @Override
    public void write(int b) {
        if (b == '\n') {
            flushLine();
        } else if (b != '\r') {
            buffer.write(b);
        }
    }

    @Override
    public void close() {
        if (buffer.size() > 0) {
            flushLine();
        }
    }

    private void flushLine() {
        onLine.accept(mask(buffer.toString(StandardCharsets.UTF_8)));
        buffer.reset();
    }

    /** A variable whose name contains KEY, TOKEN, PASSWORD or SECRET, then =, then its value. */
    private static final Pattern SECRET = Pattern.compile(
            "\\b(\\w*(?:KEY|TOKEN|PASSWORD|SECRET)\\w*)=\\S+",
            Pattern.CASE_INSENSITIVE);

    static String mask(String line) {
        return SECRET.matcher(line).replaceAll("$1=****");
    }
}
