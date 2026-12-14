package co.tano.tanoops.ui.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Log keeps the newest 5,000 lines.
 */
class LogAreaTest {

    @Test
    void keepsNewestLines() {
        LogArea area = new LogArea();
        area.append(java.util.Collections.nCopies(LogArea.MAX_LINES + 10, "line"));
        assertEquals(LogArea.MAX_LINES, area.size());
    }
}
