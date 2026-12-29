package co.tano.tanoops.scripts;

import co.tano.tanoops.Posix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.tano.tanoops.deploy.Diagnosis;
import co.tano.tanoops.deploy.StatusCheck;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.HealthReport.Health;
import co.tano.tanoops.model.HealthReport.Level;
import co.tano.tanoops.util.Resources;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code status.sh} and {@code diagnose.sh} against a fake server: real bash, git and curl,
 * real HTTP listeners for the app, and stand-ins for docker, systemctl, journalctl and nginx.
 */
class StatusScriptsTest {

    private static final String RUNNING_BACKEND = "demo-test-backend-1|running|Up 2 hours";
    private static final String STOPPED_BACKEND = "demo-test-backend-1|exited|Exited (137) 3 minutes ago";

    @TempDir
    Path dir;

    private Path bin;
    private Path fakeDocker;
    private HttpServer frontend;
    private HttpServer backend;
    private String commit;

    private static boolean have(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(have("bash", "-c", "true") && have("git", "--version") && have("curl", "--version"),
                "needs bash, git and curl");
        Posix.assumeFileModes(dir);
        frontend = http(200);
        backend = http(200);

        Path etc = Files.createDirectories(dir.resolve("etc"));
        Files.writeString(etc.resolve("app.conf"), "APP_NAME=demo\nREPO=tano/demo\nHEALTH_PATH=/health\n");
        Files.writeString(etc.resolve("test.conf"), "BRANCH=develop\nFRONTEND_DOMAIN=test.demo.io\n"
                + "BACKEND_DOMAIN=api.test.demo.io\nFRONTEND_PORT=" + frontend.getAddress().getPort()
                + "\nBACKEND_PORT=" + backend.getAddress().getPort() + "\n");

        Path checkout = Files.createDirectories(dir.resolve("apps/demo/test"));
        git(checkout, "init", "-q", "-b", "develop");
        Files.writeString(checkout.resolve("README.md"), "demo\n");
        git(checkout, "add", ".");
        git(checkout, "-c", "user.name=t", "-c", "user.email=t@example.com", "commit", "-q", "-m", "Fix the login page");
        commit = git(checkout, "rev-parse", "HEAD").strip();

        Files.writeString(dir.resolve("deploy.log"), "2026-12-29T08:00:00Z test RESULT deployed " + commit
                + " healthy\n2026-12-29T09:00:00Z test RESULT failed " + commit + " health check failed\n");

        Path proc = Files.createDirectories(dir.resolve("proc"));
        Files.writeString(proc.resolve("meminfo"), "MemTotal:        4000000 kB\nMemFree:  100 kB\n"
                + "MemAvailable:    2048000 kB\n");
        Files.writeString(proc.resolve("uptime"), "200000.55 300000.00\n");
        Files.writeString(proc.resolve("stat"), "cpu  100 0 50 800 10 0 5 0 0 0\n");

        Path nginx = Files.createDirectories(dir.resolve("nginx/sites-enabled"));
        Files.writeString(nginx.resolve("demo-test.conf"), "server {}\n");

        bin = Files.createDirectories(dir.resolve("bin"));
        fakeDocker = Files.createDirectories(dir.resolve("docker"));
        executable(bin.resolve("docker"), """
                #!/usr/bin/env bash
                case "$1" in
                    info) exit 0 ;;
                    ps) for a in "$@"; do
                            case "$a" in label=com.docker.compose.project=*) p=${a#*=}; p=${p#*=} ;; esac
                        done
                        cat "$FAKE_DOCKER/$p" 2>/dev/null; exit 0 ;;
                    logs) echo "connecting to database at db:5432"; echo "Killed"; exit 0 ;;
                esac
                exit 1
                """);
        executable(bin.resolve("systemctl"), "#!/usr/bin/env bash\nexit 0\n");
        executable(bin.resolve("journalctl"), "#!/usr/bin/env bash\nexit 0\n");
        executable(bin.resolve("nginx"), "#!/usr/bin/env bash\necho 'nginx: configuration file test is successful'\n");
        containers("demo-test-frontend-1|running|Up 2 hours", RUNNING_BACKEND);
    }

    @AfterEach
    void tearDown() {
        if (frontend != null) {
            frontend.stop(0);
        }
        if (backend != null) {
            backend.stop(0);
        }
    }

    @Test
    void statusReportsTheMachineAndAHealthyEnvironment() throws Exception {
        List<String> out = run("status.sh");
        HealthReport r = StatusCheck.parse("server", Instant.now(), out);
        String all = String.join("\n", out);

        assertTrue(r.machine().memTotalMb() > 3000, all);
        assertEquals(48, r.machine().memPercent(), all);
        assertTrue(r.machine().diskUsedPercent() >= 0, all);
        assertEquals(200000, r.machine().uptimeSeconds(), all);

        HealthReport.EnvironmentStatus test = r.environment("test");
        assertEquals("develop", test.branch(), all);
        assertEquals(commit, test.commit(), all);
        assertEquals("Fix the login page", test.subject(), all);
        assertEquals(Health.HEALTHY, test.health(), all);
        assertEquals(2, test.containers().size(), all);
        assertEquals("health check failed", test.last().orElseThrow().message(), "the newest result line");
        assertEquals(HealthReport.State.NOT_SET_UP, r.environment("prod").state());

        assertEquals(Level.OK, item(r, "containers:test").level(), all);
        assertEquals(Level.OK, item(r, "watcher").level(), all);
        assertEquals(Level.WARNING, item(r, "ssl:test").level(), "no certificate yet: " + all);
    }

    @Test
    void aStoppedBackendShowsAsDownAndTheDiagnosisNamesIt() throws Exception {
        backend.stop(0);
        backend = null;
        containers("demo-test-frontend-1|running|Up 2 hours", STOPPED_BACKEND);

        HealthReport r = StatusCheck.parse("server", Instant.now(), run("status.sh"));
        assertEquals(Health.DOWN, r.environment("test").health());
        assertEquals(0, r.environment("test").backendCode(), "000 = no answer");
        assertEquals(Level.PROBLEM, item(r, "containers:test").level());
        assertEquals(Level.PROBLEM, r.worst());

        List<String> out = run("diagnose.sh", "test");
        Diagnosis.Report report = new Diagnosis.Report(Diagnosis.parse(out));
        Diagnosis.Finding cause = report.cause().orElseThrow(() -> new AssertionError(String.join("\n", out)));
        assertEquals("container:test", cause.id(), report.text());
        assertTrue(cause.message().contains("demo-test-backend-1 is stopped (Exited (137)"), cause.message());
        assertEquals(List.of("connecting to database at db:5432", "Killed"), cause.evidence());
        assertTrue(report.findings().stream().anyMatch(f -> f.id().equals("health:test")
                && f.message().contains("backend") && f.message().contains("does not answer")), report.text());
        assertTrue(report.findings().stream().anyMatch(f -> f.id().equals("last-deploy:test")
                && f.level() == Level.WARNING), report.text());
    }

    @Test
    void diagnosisOfAHealthyEnvironmentFindsNoProblem() throws Exception {
        List<String> out = run("diagnose.sh", "test");
        Diagnosis.Report report = new Diagnosis.Report(Diagnosis.parse(out));
        assertTrue(report.cause().isEmpty(), report.text());
        assertTrue(report.findings().stream().anyMatch(f -> f.id().equals("site:test") && f.level() == Level.OK),
                report.text());
    }

    @Test
    void diagnosisOfAnEnvironmentThatIsNotSetUp() throws Exception {
        Diagnosis.Report report = new Diagnosis.Report(Diagnosis.parse(run("diagnose.sh", "prod")));
        assertEquals("setup:prod", report.cause().orElseThrow().id(), report.text());
    }

    @Test
    void withoutAnAppTheStatusSaysSo() throws Exception {
        Files.delete(dir.resolve("etc/app.conf"));
        HealthReport r = StatusCheck.parse("server", Instant.now(), run("status.sh"));
        assertEquals(Level.PROBLEM, item(r, "app").level());
        assertTrue(r.environments().isEmpty());
    }

    @Test
    void diagnoseRefusesAnUnknownEnvironment() throws Exception {
        assertEquals(2, exit("diagnose.sh", "qa"));
    }

    private static HealthReport.Item item(HealthReport r, String name) {
        return r.items().stream().filter(i -> i.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no item " + name + " in " + r.items()));
    }

    private void containers(String... lines) throws IOException {
        Files.writeString(fakeDocker.resolve("demo-test"), String.join("\n", lines) + "\n");
    }

    private List<String> run(String script, String... args) throws Exception {
        Process p = start(script, args);
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "script hung");
        assertEquals(0, p.exitValue(), out);
        return out.lines().toList();
    }

    private int exit(String script, String... args) throws Exception {
        Process p = start(script, args);
        p.getInputStream().readAllBytes();
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "script hung");
        return p.exitValue();
    }

    private Process start(String script, String... args) throws IOException {
        Path file = dir.resolve(script);
        Files.writeString(file, Resources.script(script));
        List<String> command = new ArrayList<>(List.of("bash", file.toString()));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> env = new HashMap<>(Map.of(
                "TANOOPS_ETC", dir.resolve("etc").toString(),
                "TANOOPS_APPS", dir.resolve("apps").toString(),
                "TANOOPS_LOG", dir.resolve("deploy.log").toString(),
                "TANOOPS_PROC", dir.resolve("proc").toString(),
                "TANOOPS_CERTS", dir.resolve("certs").toString(),
                "TANOOPS_NGINX", dir.resolve("nginx").toString(),
                "TANOOPS_NGINX_LOG", dir.resolve("nginx-error.log").toString(),
                "FAKE_DOCKER", fakeDocker.toString()));
        env.put("PATH", bin + java.io.File.pathSeparator + System.getenv("PATH"));
        pb.environment().putAll(env);
        return pb.start();
    }

    private static HttpServer http(int code) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(code, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static String git(Path dir, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", dir.toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), out);
        return out;
    }

    private static void executable(Path file, String text) throws IOException {
        Files.writeString(file, text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}
