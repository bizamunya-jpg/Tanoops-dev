package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.BashSyntax;
import co.tano.tanoops.deploy.Diagnosis.Area;
import co.tano.tanoops.deploy.Diagnosis.Finding;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport.Level;
import co.tano.tanoops.model.Ports;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Reading {@code diagnose.sh}'s findings and explaining them.
 */
class DiagnosisTest {

    @Test
    void findingsKeepTheirOrderAndEvidence() {
        List<Finding> findings = Diagnosis.parse(List.of(
                "FIND ok disk Disk 40% used",
                "FIND ok docker Docker is running",
                "FIND ok container:test Container demo-test-frontend-1 is running (Up 2 hours)",
                "FIND problem container:test Container demo-test-backend-1 is stopped (Exited (137) 3 minutes ago)",
                "DETAIL container:test Error: cannot connect to database",
                "DETAIL container:test Killed",
                "DETAIL other:id not mine",
                "noise",
                "FIND problem health:test The test backend on 127.0.0.1:8200/health does not answer"));
        assertEquals(5, findings.size());
        Finding stopped = findings.get(3);
        assertEquals(Level.PROBLEM, stopped.level());
        assertEquals(Area.APP, stopped.area());
        assertEquals(List.of("Error: cannot connect to database", "Killed"), stopped.evidence());
        assertTrue(stopped.fix().contains("test logs"), stopped.fix());
        assertTrue(findings.get(2).evidence().isEmpty());
        assertEquals("", findings.get(0).fix(), "nothing to do for a finding that is fine");
    }

    @Test
    void theFirstProblemIsTheLikelyCause() {
        Diagnosis.Report report = new Diagnosis.Report(Diagnosis.parse(List.of(
                "FIND ok disk Disk 40% used",
                "FIND warn memory Programs were stopped for lack of memory",
                "FIND problem container:test Container demo-test-backend-1 is stopped (Exited (137))",
                "FIND problem health:test The test backend does not answer")));
        Finding cause = report.cause().orElseThrow();
        assertEquals("container:test", cause.id());
        String text = report.text();
        assertTrue(text.startsWith("Likely cause: Container demo-test-backend-1 is stopped"), text);
        assertTrue(text.contains("✗ App: The test backend does not answer"), text);
        assertTrue(text.contains("! Server: Programs were stopped"), text);
    }

    @Test
    void noProblemNoCause() {
        Diagnosis.Report report = new Diagnosis.Report(Diagnosis.parse(List.of("FIND ok disk fine")));
        assertFalse(report.cause().isPresent());
        assertTrue(report.text().startsWith("No problem found."));
    }

    @Test
    void everyServerIdHasAnAreaAndAFix() {
        for (String id : List.of("disk", "memory", "docker", "nginx", "nginx-config", "setup:test", "paused:test",
                "last-deploy:prod", "container:staging", "health:test", "site:test", "boot", "watcher")) {
            assertFalse(Diagnosis.fix(id).isEmpty(), id);
        }
        assertEquals(Area.NGINX, Diagnosis.area("site:prod"));
        assertEquals(Area.BOOT, Diagnosis.area("boot"));
        assertEquals(Area.SERVER, Diagnosis.area("disk"));
    }

    @Test
    void stepNamesTheEnvironmentOrAll() throws Exception {
        Environment test = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
                Ports.defaultFor("test"));
        assertEquals(List.of("test"), Diagnosis.step(test).args());
        assertEquals(List.of("all"), Diagnosis.step(null).args());
        BashSyntax.assertValid(Diagnosis.step(test).command());
        assertEquals("diagnose.sh", Diagnosis.step(null).name());
    }
}
