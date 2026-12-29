package co.tano.tanoops.ui.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Log keeps the newest 5,000 lines; filter and pause.
 */
class LogAreaTest {

    @Test
    void keepsNewestLines() {
        LogArea area = new LogArea();
        area.append(Collections.nCopies(LogArea.MAX_LINES + 10, "line"));
        assertEquals(LogArea.MAX_LINES, area.size());
    }

    @Test
    void filterShowsMatchingLinesIgnoringCase() {
        LogArea area = new LogArea();
        area.append(List.of("GET / 200", "ERROR db refused", "GET /health 200", "error: timeout"));
        area.setFilter(" error ");
        assertEquals(List.of("ERROR db refused", "error: timeout"), area.visible());
        area.setFilter("");
        assertEquals(4, area.visible().size());
    }

    @Test
    void pausedKeepsCollecting() {
        LogArea area = new LogArea();
        area.setPaused(true);
        area.append(List.of("a", "b"));
        assertTrue(area.paused());
        assertEquals(2, area.size());
        area.setPaused(false);
        assertEquals(List.of("a", "b"), area.visible());
    }
}
