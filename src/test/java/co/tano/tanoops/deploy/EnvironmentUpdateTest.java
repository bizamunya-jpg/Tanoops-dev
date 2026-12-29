package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.BashSyntax;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Steps for new values and for a new branch, domains or ports of one environment.
 */
class EnvironmentUpdateTest {

    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final Environment PROD = new Environment("prod", "main", "demo.io", "api.demo.io",
            Ports.defaultFor("prod"));
    private static final String ENV_FILE = "DB_PASSWORD=hunter2\n";

    private static AppConfig app(Environment test) {
        return new AppConfig("demo", "tano/demo", "/health", List.of(test, PROD));
    }

    private static Environment test(String branch, String domain, int front) {
        return new Environment("test", branch, domain, "api." + domain, new Ports(front, 8200));
    }

    @Test
    void valuesAreUploadedThenTheEnvironmentRestarts() throws Exception {
        List<Step> steps = EnvironmentUpdate.values(app(TEST), TEST, ENV_FILE);
        Step.Upload upload = (Step.Upload) steps.get(0);
        assertEquals("/apps/demo/test/.env", upload.remotePath());
        assertEquals(0600, upload.mode());
        assertEquals(ENV_FILE, new String(upload.content(), StandardCharsets.UTF_8));
        Step.Command restart = (Step.Command) steps.getLast();
        assertEquals("sudo -n -u deploy -H /opt/tanoops/deploy.sh 'test' --restart", restart.command());
        for (Step s : steps) {
            if (s instanceof Step.Command c) {
                assertFalse(c.command().contains("hunter2"), "values never in a command");
                BashSyntax.assertValid(c.command());
            }
        }
    }

    @Test
    void changeKnowsWhatDiffers() {
        assertEquals(new EnvironmentUpdate.Change(true, false, false),
                EnvironmentUpdate.Change.between(TEST, test("feature/x", "test.demo.io", 3200)));
        assertEquals(new EnvironmentUpdate.Change(false, true, true),
                EnvironmentUpdate.Change.between(TEST, test("develop", "qa.demo.io", 3300)));
        assertFalse(EnvironmentUpdate.Change.between(TEST, TEST).any());
        assertThrows(IllegalArgumentException.class, () -> EnvironmentUpdate.Change.between(TEST, PROD));
    }

    @Test
    void newPortsAreCheckedFirstAndTheSiteIsRewritten() {
        Environment after = test("develop", "test.demo.io", 3300);
        List<Step> steps = EnvironmentUpdate.settings(app(after), TEST, after, ENV_FILE);
        Step.Script ports = (Step.Script) steps.get(0);
        assertEquals("ports-free.sh", ports.name());
        assertEquals(List.of("demo-test", "3300", "8200"), ports.args());
        Step.Upload conf = (Step.Upload) steps.get(1);
        assertEquals("/etc/tanoops/test.conf", conf.remotePath());
        assertTrue(new String(conf.content(), StandardCharsets.UTF_8).contains("FRONTEND_PORT=3300\n"));
        assertTrue(steps.stream().anyMatch(s -> s instanceof Step.Upload u
                && u.remotePath().equals("/apps/demo/test/.env") && u.mode() == 0600));
        assertTrue(steps.stream().anyMatch(s -> s instanceof Step.Script sc && sc.name().equals("nginx-site.sh")));
        assertEquals(DeployPlan.restart(after), EnvironmentUpdate.apply(TEST, after));
    }

    @Test
    void samePortsAreNotCheckedAndANewBranchIsDeployed() {
        Environment after = test("release", "test.demo.io", 3200);
        List<Step> steps = EnvironmentUpdate.settings(app(after), TEST, after, ENV_FILE);
        assertFalse(steps.stream().anyMatch(s -> s instanceof Step.Script sc && sc.name().equals("ports-free.sh")));
        assertTrue(EnvironmentUpdate.apply(TEST, after).command().endsWith("'test' --force"));
    }

    @Test
    void theAppMustAlreadyHoldTheChangedEnvironment() {
        Environment after = test("release", "test.demo.io", 3200);
        assertThrows(IllegalArgumentException.class, () -> EnvironmentUpdate.settings(app(TEST), TEST, after, ""));
    }

    @Test
    void certificateCheck() throws Exception {
        Step.Command check = EnvironmentUpdate.hasCertificate(app(TEST), TEST);
        assertEquals("test -e '/etc/letsencrypt/live/demo-test/cert.pem'", check.command());
        BashSyntax.assertValid(check.command());
    }
}
