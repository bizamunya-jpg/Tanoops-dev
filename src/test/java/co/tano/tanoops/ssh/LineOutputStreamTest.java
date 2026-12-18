package co.tano.tanoops.ssh;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Output is split into lines, and secret-looking values never reach the log.
 */
class LineOutputStreamTest {

    // ---- Splitting into lines (already works: read these to see how the class is used) ----

    @Test
    void splitsOutputIntoLines() throws IOException {
        List<String> lines = new ArrayList<>();
        try (LineOutputStream out = new LineOutputStream(lines::add)) {
            out.write("first\r\nsecond\nthird".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(List.of("first", "second", "third"), lines);
    }

    // ---- Masking (your exercise: make these pass by implementing mask()) ----

    @Test
    void leavesOrdinaryLinesAlone() {
        assertEquals("Building image tanoops-demo...", LineOutputStream.mask("Building image tanoops-demo..."));
        assertEquals("PORT=3000", LineOutputStream.mask("PORT=3000"));
    }

    @Test
    void masksPasswordValues() {
        assertEquals("DB_PASSWORD=****", LineOutputStream.mask("DB_PASSWORD=hunter2"));
    }

    @Test
    void masksKeyTokenAndSecretValues() {
        assertEquals("API_KEY=****", LineOutputStream.mask("API_KEY=abc123"));
        assertEquals("GITHUB_TOKEN=****", LineOutputStream.mask("GITHUB_TOKEN=ghp_xyz"));
        assertEquals("JWT_SECRET=****", LineOutputStream.mask("JWT_SECRET=s3cr3t"));
    }

    @Test
    void ignoresLetterCase() {
        assertEquals("db_password=****", LineOutputStream.mask("db_password=hunter2"));
    }

    @Test
    void masksOnlyTheValueAndKeepsTheRestOfTheLine() {
        assertEquals("export API_KEY=**** PORT=8000",
                LineOutputStream.mask("export API_KEY=abc123 PORT=8000"));
    }

    @Test
    void masksSeveralSecretsOnOneLine() {
        assertEquals("A_TOKEN=**** B_SECRET=****", LineOutputStream.mask("A_TOKEN=x1 B_SECRET=y2"));
    }
}
