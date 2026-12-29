package co.tano.tanoops.deploy;

import static co.tano.tanoops.deploy.EnvFileTest.APP;
import static co.tano.tanoops.deploy.EnvFileTest.TEST;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.BashSyntax;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.util.Resources;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Server steps for the first deploy, nginx, the watcher and rollbacks.
 */
class DeployPlanTest {

    private static final Environment PROD = new Environment("prod", "main", "demo.io", "api.demo.io",
            Ports.defaultFor("prod"));
    private static final AppConfig BOTH = new AppConfig("demo", "tano/demo", "/health", List.of(TEST, PROD));

    private static List<String> commands(List<Step> steps) {
        List<String> commands = new ArrayList<>();
        for (Step step : steps) {
            switch (step) {
                case Step.Command c -> commands.add(c.command());
                case Step.Script s -> commands.add(s.command());
                case Step.Upload u -> {
                }
            }
        }
        return commands;
    }

    @Test
    void configFilesAreKeyValueLines() {
        assertEquals("# Managed by TanoOps\nAPP_NAME=demo\nREPO=tano/demo\nHEALTH_PATH=/health\n",
                DeployPlan.appConfig(APP));
        assertEquals("""
                # Managed by TanoOps
                BRANCH=develop
                FRONTEND_DOMAIN=test.demo.io
                BACKEND_DOMAIN=api.test.demo.io
                FRONTEND_PORT=3200
                BACKEND_PORT=8200
                """, DeployPlan.envConfig(TEST));
    }

    @Test
    void installToolsUploadsTheScripts() {
        List<Step> steps = DeployPlan.installTools(APP);
        Step.Upload deploy = (Step.Upload) steps.get(1);
        assertEquals("/opt/tanoops/deploy.sh", deploy.remotePath());
        assertEquals(0755, deploy.mode());
        assertArrayEquals(Resources.script("deploy.sh").getBytes(StandardCharsets.UTF_8), deploy.content());
        assertEquals("/opt/tanoops/tanoops-watcher.sh", ((Step.Upload) steps.get(2)).remotePath());
        Step.Upload conf = (Step.Upload) steps.get(3);
        assertEquals("/etc/tanoops/app.conf", conf.remotePath());
        assertEquals(0644, conf.mode());
    }

    @Test
    void firstDeployRunsInOrderAndKeepsSecretsOutOfCommands() throws Exception {
        String envFile = EnvFile.render(APP, TEST, Map.of("SECRET_KEY", "hunter2-very-secret"));
        List<Step> steps = DeployPlan.firstDeploy(APP, TEST, envFile);
        assertEquals(List.of(
                "Save the test configuration",
                "Check that ports 3200 and 8200 are free",
                "Clone tano/demo (develop)",
                "Upload the test .env",
                "Give the .env to the deploy account",
                "Upload the nginx site demo-test",
                "Install the nginx site demo-test",
                "Build, start and health-check test"), steps.stream().map(Step::label).toList());

        Step.Upload env = (Step.Upload) steps.get(3);
        assertEquals("/apps/demo/test/.env", env.remotePath());
        assertEquals(0600, env.mode());
        assertFalse(env.toString().contains("hunter2"), "uploads never print their content");

        Step.Script ports = (Step.Script) steps.get(1);
        assertEquals(List.of("demo-test", "3200", "8200"), ports.args());
        assertEquals("sudo -n -u deploy -H /opt/tanoops/deploy.sh 'test' --force",
                ((Step.Command) steps.getLast()).command());

        for (String command : commands(steps)) {
            assertFalse(command.contains("hunter2"), command);
            BashSyntax.assertValid(command);
        }
    }

    @Test
    void firstDeployOnlyForTheAppsOwnEnvironments() {
        assertThrows(IllegalArgumentException.class, () -> DeployPlan.firstDeploy(APP, PROD, ""));
        assertEquals(8, DeployPlan.firstDeploy(BOTH, PROD, "").size());
    }

    @Test
    void parsesTheDeployKey() {
        assertEquals(Optional.of("ssh-ed25519 AAAAC3Nza+/x= tanoops-deploy@vps1"), DeployPlan.parseDeployKey(List.of(
                "Creating the server's read-only GitHub key", "DEPLOY_KEY ssh-ed25519 AAAAC3Nza+/x= tanoops-deploy@vps1")));
        assertEquals(Optional.empty(), DeployPlan.parseDeployKey(List.of("DEPLOY_KEY ssh-rsa AAAA x; rm -rf /")));
        assertEquals(Optional.empty(), DeployPlan.parseDeployKey(List.of()));
    }

    // ---- nginx ----

    @Test
    void nginxSiteHasABlockPerDomain() {
        String site = NginxConfig.site(APP, TEST);
        assertEquals(2, site.split("server \\{", -1).length - 1);
        assertTrue(site.contains("server_name test.demo.io;"));
        assertTrue(site.contains("server_name api.test.demo.io;"));
        assertTrue(site.contains("proxy_pass http://127.0.0.1:3200;"));
        assertTrue(site.contains("proxy_pass http://127.0.0.1:8200;"));
        assertTrue(site.contains("proxy_set_header Connection $tanoops_connection_upgrade;"));
        assertFalse(site.contains("%"), "every placeholder filled");
        assertEquals(site.chars().filter(c -> c == '{').count(), site.chars().filter(c -> c == '}').count());
    }

    @Test
    void nginxInstallStagesThenInstalls() {
        List<Step> steps = NginxConfig.install(APP, TEST);
        Step.Upload upload = (Step.Upload) steps.get(0);
        assertEquals("/etc/tanoops/nginx/demo-test.conf", upload.remotePath());
        assertEquals(0644, upload.mode());
        assertEquals(List.of("demo-test"), ((Step.Script) steps.get(1)).args());
    }

    @Test
    void httpsCommand() throws Exception {
        Step.Command withEmail = NginxConfig.https(APP, TEST, " ops@tano.co ");
        assertEquals("certbot --nginx --non-interactive --agree-tos --redirect --cert-name 'demo-test'"
                + " -m 'ops@tano.co' -d 'test.demo.io' -d 'api.test.demo.io'", withEmail.command());
        BashSyntax.assertValid(withEmail.command());
        assertTrue(NginxConfig.https(APP, TEST, null).command().contains("--register-unsafely-without-email"));
        assertThrows(IllegalArgumentException.class, () -> NginxConfig.https(APP, TEST, "x'; reboot; '"));
    }

    // ---- watcher ----

    @Test
    void watcherInstallsTheUnitAndStartsIt() throws Exception {
        List<Step> steps = WatcherInstall.steps();
        Step.Upload unit = (Step.Upload) steps.get(0);
        assertEquals("/etc/systemd/system/tanoops-watcher.service", unit.remotePath());
        String text = new String(unit.content(), StandardCharsets.UTF_8);
        assertTrue(text.contains("User=deploy"));
        assertTrue(text.contains("ExecStart=" + DeployPlan.WATCHER_SCRIPT));
        BashSyntax.assertValid(((Step.Command) steps.get(1)).command());
    }

    // ---- rollback ----

    private static String line(String time, String env, String result, String commit) {
        return time + " " + env + " RESULT " + result + " " + commit + " message";
    }

    @Test
    void rollbackChoicesAreEarlierHealthyCommitsNewestFirst() {
        String a = "a".repeat(40);
        String b = "b".repeat(40);
        String c = "c".repeat(40);
        List<String> history = List.of(
                line("2026-12-01T10:00:00Z", "test", "deployed", a),
                line("2026-12-02T10:00:00Z", "test", "deployed", b),
                line("2026-12-02T11:00:00Z", "prod", "deployed", c),
                line("2026-12-03T10:00:00Z", "test", "failed", c),
                line("2026-12-04T10:00:00Z", "test", "deployed", a),
                line("2026-12-05T10:00:00Z", "test", "deployed", c),
                "garbage line");
        List<DeployRecord> choices = Rollback.choices(history, TEST);
        assertEquals(List.of(a, b), choices.stream().map(DeployRecord::commit).toList(),
                "c is running; a once (newest); failed and prod lines left out");
        assertEquals(Instant.parse("2026-12-04T10:00:00Z"), choices.getFirst().time());
    }

    @Test
    void rollbackCommands() throws Exception {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        Step.Command to = Rollback.to(TEST, sha);
        assertEquals("sudo -n -u deploy -H /opt/tanoops/deploy.sh 'test' --to " + sha, to.command());
        assertEquals("Return test to 0123456", to.label());
        assertThrows(IllegalArgumentException.class, () -> Rollback.to(TEST, "HEAD; reboot"));
        BashSyntax.assertValid(Rollback.history().command());
    }

    @Test
    void productionRollbackNeedsTheTypedName() {
        assertTrue(Rollback.confirmed(APP, TEST, null));
        assertFalse(Rollback.confirmed(BOTH, PROD, "dem"));
        assertTrue(Rollback.confirmed(BOTH, PROD, " demo "));
    }

    // ---- deploy records ----

    @Test
    void parsesDeployLogAndOutputLines() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        DeployRecord logged = DeployRecord.parse("2026-12-23T08:00:00Z staging RESULT failed " + sha
                + " not healthy; returned to abcdef0").orElseThrow();
        assertEquals("staging", logged.environment());
        assertEquals(DeployRecord.Result.FAILED, logged.result());
        assertEquals("not healthy; returned to abcdef0", logged.message());
        assertEquals("0123456", logged.shortCommit());
        assertFalse(logged.success());

        Instant now = Instant.parse("2026-12-23T09:00:00Z");
        DeployRecord printed = DeployRecord.parseOutput("RESULT rollback " + sha + " healthy", "prod", now)
                .orElseThrow();
        assertTrue(printed.success());
        assertEquals(now, printed.time());

        assertTrue(DeployRecord.parse("2026-12-23T08:00:00Z test   changed: M file").isEmpty());
        assertTrue(DeployRecord.parse("yesterday test RESULT deployed " + sha + " x").isEmpty());
        assertTrue(DeployRecord.parseOutput("  RESULT maybe " + sha, "test", now).isEmpty());
    }
}
