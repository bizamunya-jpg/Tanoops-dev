package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.HealthReport.EnvironmentStatus;
import co.tano.tanoops.model.HealthReport.Health;
import co.tano.tanoops.model.HealthReport.Level;
import co.tano.tanoops.model.HealthReport.State;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Reading {@code status.sh}'s output into a health report.
 */
class StatusCheckTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    private static final List<String> OUTPUT = List.of(
            "STAT cpu 12",
            "STAT cpus 2",
            "STAT mem 1500 3900",
            "STAT disk 61 20480",
            "STAT uptime 86400",
            "ITEM ok memory 2400 MB of 3900 MB memory free",
            "ITEM warn ssl:prod The prod HTTPS certificate expires soon (Jan 5 2027)",
            "ITEM problem containers:test Stopped or crashing in test: demo-test-backend-1",
            "ENV test develop " + SHA + " ready Fix the login page",
            "HEALTH test 200 000",
            "CONTAINER test demo-test-frontend-1 running Up 2 hours",
            "CONTAINER test demo-test-backend-1 exited Exited (137) 3 minutes ago",
            "DEPLOY 2026-12-29T09:00:00Z test RESULT deployed " + SHA + " healthy",
            "ENV prod main " + SHA + " paused Release 1.2",
            "HEALTH prod 200 204",
            "some other line",
            "ITEM nonsense x y");

    @Test
    void readsTheMachine() {
        HealthReport r = StatusCheck.parse("203.0.113.7", NOW, OUTPUT);
        assertEquals(12, r.machine().cpuPercent());
        assertEquals(2, r.machine().cpus());
        assertEquals(38, r.machine().memPercent());
        assertEquals(61, r.machine().diskUsedPercent());
        assertEquals(20480, r.machine().diskFreeMb());
        assertEquals(86400, r.machine().uptimeSeconds());
        assertEquals(NOW, r.checked());
    }

    @Test
    void readsEachEnvironment() {
        HealthReport r = StatusCheck.parse("203.0.113.7", NOW, OUTPUT);
        EnvironmentStatus test = r.environment("test");
        assertEquals("develop", test.branch());
        assertEquals("0123456", test.shortCommit());
        assertEquals("Fix the login page", test.subject());
        assertEquals(State.READY, test.state());
        assertEquals(Health.DOWN, test.health(), "a backend that does not answer is down");
        assertEquals(2, test.containers().size());
        assertFalse(test.containers().get(1).ok());
        assertTrue(test.containers().get(0).ok());
        DeployRecord last = test.last().orElseThrow();
        assertEquals(DeployRecord.Result.DEPLOYED, last.result());

        EnvironmentStatus prod = r.environment("prod");
        assertEquals(State.PAUSED, prod.state());
        assertEquals(Health.HEALTHY, prod.health());

        EnvironmentStatus staging = r.environment("staging");
        assertEquals(State.NOT_SET_UP, staging.state());
        assertEquals(Health.UNKNOWN, staging.health());
        assertNull(staging.commit());
    }

    @Test
    void itemsNeedingAttentionComeProblemsFirst() {
        HealthReport r = StatusCheck.parse("203.0.113.7", NOW, OUTPUT);
        assertEquals(3, r.items().size(), "the garbled ITEM line is ignored");
        assertEquals(Level.PROBLEM, r.worst());
        List<HealthReport.Item> attention = r.attention();
        assertEquals(List.of("containers:test", "ssl:prod"), attention.stream().map(HealthReport.Item::name).toList());
    }

    @Test
    void emptyOutputIsAnEmptyReportNotAnError() {
        HealthReport r = StatusCheck.parse("host", NOW, List.of());
        assertEquals(-1, r.machine().cpuPercent());
        assertEquals(-1, r.machine().memPercent());
        assertEquals(Level.OK, r.worst());
        assertTrue(r.environments().isEmpty());
    }

    @Test
    void garbledLinesAreIgnored() {
        HealthReport r = StatusCheck.parse("host", NOW, List.of("STAT cpu lots", "STAT mem 5", "HEALTH test 200 200",
                "ENV qa main " + SHA + " ready x", "ENV test main nothex ready", "HEALTH test 2000 200"));
        assertEquals(-1, r.machine().cpuPercent());
        assertEquals(-1, r.machine().memTotalMb());
        assertEquals(1, r.environments().size(), "unknown environments are skipped");
        assertNull(r.environment("test").commit());
        assertEquals(Health.UNKNOWN, r.environment("test").health());
    }

    @Test
    void anUnhealthyRunningContainerIsNotOk() {
        assertFalse(new HealthReport.Container("x", "running", "Up 5 minutes (unhealthy)").ok());
        assertTrue(new HealthReport.Container("x", "exited", "Exited (0) 1 hour ago").ok());
    }

    @Test
    void aRedirectIsNotHealthy() {
        HealthReport r = StatusCheck.parse("host", NOW, List.of("ENV test main " + SHA + " ready x",
                "HEALTH test 301 200"));
        assertEquals(Health.DOWN, r.environment("test").health());
    }
}
