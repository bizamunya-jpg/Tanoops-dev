package co.tano.tanoops.ui.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import co.tano.tanoops.model.HealthReport;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Short texts on screens.
 */
class FormatTest {

    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    @Test
    void ago() {
        assertEquals("just now", Format.ago(NOW.minusSeconds(30), NOW));
        assertEquals("just now", Format.ago(NOW.plusSeconds(30), NOW), "a clock a little ahead");
        assertEquals("5 min ago", Format.ago(NOW.minusSeconds(300), NOW));
        assertEquals("3 h ago", Format.ago(NOW.minusSeconds(3 * 3600 + 59), NOW));
        assertEquals("1 day ago", Format.ago(NOW.minusSeconds(86400), NOW));
        assertEquals("4 days ago", Format.ago(NOW.minusSeconds(4 * 86400), NOW));
    }

    @Test
    void machineLeavesOutWhatIsUnknown() {
        assertEquals("CPU 12% · RAM 25% of 3.9 GB · Disk 61%",
                Format.machine(new HealthReport.Machine(12, 2, 1000, 4000, 61, 9000, 100)));
        assertEquals("Disk 61%", Format.machine(new HealthReport.Machine(-1, -1, -1, -1, 61, -1, -1)));
        assertEquals("No machine figures", Format.machine(HealthReport.Machine.UNKNOWN));
    }

    @Test
    void sizesAndUptime() {
        assertEquals("512 MB", Format.gb(512));
        assertEquals("1.5 GB", Format.gb(1536));
        assertEquals("8 min", Format.uptime(480));
        assertEquals("5 h 12 min", Format.uptime(5 * 3600 + 12 * 60));
        assertEquals("1 day 2 h", Format.uptime(86400 + 2 * 3600));
        assertEquals("production", Format.envName("prod"));
    }
}
