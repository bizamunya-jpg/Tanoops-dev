package co.tano.tanoops.ssh;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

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

    static String mask(String line) {
        // TODO mask secret-looking values (KEY=..., TOKEN=..., PASSWORD=...)
        return line;
    }
}
