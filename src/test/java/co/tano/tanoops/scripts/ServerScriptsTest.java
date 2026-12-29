package co.tano.tanoops.scripts;

import co.tano.tanoops.Posix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.tano.tanoops.deploy.ServerCheck;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Bundled server scripts: valid bash, and the check runs to the end on this machine.
 */
class ServerScriptsTest {

    @TempDir
    Path dir;

    private static boolean haveBash() {
        try {
            return new ProcessBuilder("bash", "-c", "true").start().waitFor(10, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    private record Result(int exit, List<String> lines) {
    }

    private Result bash(String script, String... args) throws Exception {
        return bashWith(Map.of(), script, args);
    }

    private Result bashWith(Map<String, String> env, String script, String... args) throws Exception {
        Path file = dir.resolve("script.sh");
        Files.writeString(file, Resources.script(script));
        List<String> command = new java.util.ArrayList<>(List.of("bash", file.toString()));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        pb.environment().putAll(env);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "script hung");
        return new Result(p.exitValue(), out.lines().toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"check-server.sh", "prepare-server.sh", "disable-password-login.sh", "deploy.sh",
            "nginx-site.sh", "ports-free.sh", "tanoops-watcher.sh", "deploy-key.sh", "setup-env.sh", "status.sh", "diagnose.sh",
            "team-keys.sh"})
    void isValidBash(String script) throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        Path file = dir.resolve(script);
        Files.writeString(file, Resources.script(script));
        Process p = new ProcessBuilder("bash", "-n", file.toString()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), out);
        assertTrue(Resources.script(script).startsWith("#!/usr/bin/env bash\n"), "LF line endings and a shebang");
    }

    @Test
    void checkRunsToTheEndAndReportsEveryArea() throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        Result result = bash("check-server.sh");
        assertEquals(0, result.exit(), String.join("\n", result.lines()));
        ServerCheck.Report report = ServerCheck.parse(result.lines());
        assertTrue(report.complete(), String.join("\n", result.lines()));
        for (String id : List.of("os", "systemd", "sudo", "panel", "docker", "nginx", "certbot", "memory", "disk")) {
            assertTrue(report.item(id).isPresent(), "missing " + id + " in\n" + String.join("\n", result.lines()));
        }
        long unparsed = result.lines().stream().filter(l -> l.startsWith("CHECK ")).count() - report.items().size();
        assertEquals(0, unparsed, "every CHECK line parses");
    }

    @Test
    void prepareRefusesBadInputBeforeChangingAnything() throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        // Not root here, so it stops at the first check with "unsuitable" (2), having done nothing.
        assumeTrue(!"root".equals(System.getProperty("user.name")), "running as root");
        assertEquals(2, bash("prepare-server.sh", "ssh-ed25519 AAAA tanoops-x").exit());
        assertEquals(1, bash("disable-password-login.sh").exit());
    }

    // ---- nginx-site.sh, with a fake nginx that refuses any site containing BROKEN ----

    private Map<String, String> nginxEnv() throws IOException {
        Path bin = Files.createDirectories(dir.resolve("bin"));
        executable(bin.resolve("nginx"), """
                #!/usr/bin/env bash
                if [ "$1" = "-t" ]; then
                    if grep -qs BROKEN "$TANOOPS_NGINX_DIR"/sites-enabled/*; then
                        echo "nginx: [emerg] unknown directive BROKEN"; exit 1
                    fi
                    echo "nginx: configuration file test is successful"; exit 0
                fi
                [ "$1" = "-s" ] && echo reload >> "$TANOOPS_NGINX_DIR/reloads"
                """);
        Files.createDirectories(dir.resolve("etc/nginx"));
        return Map.of("TANOOPS_ETC", dir.resolve("etc").toString(),
                "TANOOPS_NGINX_DIR", dir.resolve("nginx").toString(),
                "TANOOPS_NGINX", bin.resolve("nginx").toString(),
                "PATH", "/usr/bin:/bin");
    }

    private void stage(String text) throws IOException {
        Files.writeString(dir.resolve("etc/nginx/demo-test.conf"), text);
    }

    @Test
    void nginxSiteInstallsEnablesAndReloads() throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        Map<String, String> env = nginxEnv();
        stage("server { server_name test.demo.io; }\n");
        Result r = bashWith(env, "nginx-site.sh", "demo-test");
        assertEquals(0, r.exit(), String.join("\n", r.lines()));
        Path nginx = dir.resolve("nginx");
        assertEquals("server { server_name test.demo.io; }\n",
                Files.readString(nginx.resolve("sites-available/demo-test.conf")));
        assertTrue(Files.isSymbolicLink(nginx.resolve("sites-enabled/demo-test.conf")));
        assertTrue(Files.readString(nginx.resolve("conf.d/tanoops-upgrade.conf")).contains("$tanoops_connection_upgrade"));
        assertEquals(List.of("reload"), Files.readAllLines(nginx.resolve("reloads")));
    }

    @Test
    void nginxSiteRestoresThePreviousConfigWhenRefused() throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        Map<String, String> env = nginxEnv();
        stage("server { server_name good; }\n");
        assertEquals(0, bashWith(env, "nginx-site.sh", "demo-test").exit());

        stage("server { BROKEN; }\n");
        Result r = bashWith(env, "nginx-site.sh", "demo-test");
        assertEquals(1, r.exit());
        assertTrue(r.lines().stream().anyMatch(l -> l.contains("previous configuration was restored")), r.lines().toString());
        Path nginx = dir.resolve("nginx");
        assertEquals("server { server_name good; }\n", Files.readString(nginx.resolve("sites-available/demo-test.conf")));
        assertEquals(1, Files.readAllLines(nginx.resolve("reloads")).size(), "not reloaded with the broken site");
        assertTrue(Files.notExists(nginx.resolve("sites-available/demo-test.conf.tanoops-previous")));
    }

    @Test
    void nginxSiteRefusedTheFirstTimeLeavesNothingBehind() throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        Map<String, String> env = nginxEnv();
        stage("server { BROKEN; }\n");
        assertEquals(1, bashWith(env, "nginx-site.sh", "demo-test").exit());
        Path nginx = dir.resolve("nginx");
        assertTrue(Files.notExists(nginx.resolve("sites-available/demo-test.conf")));
        assertFalse(Files.exists(nginx.resolve("sites-enabled/demo-test.conf"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.notExists(nginx.resolve("conf.d/tanoops-upgrade.conf")));
        assertEquals(2, bashWith(env, "nginx-site.sh", "../etc").exit(), "names are validated");
    }

    // ---- ports-free.sh, with fake ss and docker ----

    @Test
    void portsFreeTellsWhichProgramHoldsAPort() throws Exception {
        assumeTrue(haveBash(), "bash not installed");
        Path bin = Files.createDirectories(dir.resolve("bin"));
        executable(bin.resolve("ss"), """
                #!/usr/bin/env bash
                case "$*" in
                    *":3200"*) echo 'LISTEN 0 511 0.0.0.0:3200 0.0.0.0:* users:(("node",pid=42,fd=3))' ;;
                    *":8200"*) echo 'LISTEN 0 4096 127.0.0.1:8200 0.0.0.0:* users:(("docker-proxy",pid=7,fd=4))' ;;
                esac
                """);
        executable(bin.resolve("docker"), """
                #!/usr/bin/env bash
                echo '127.0.0.1:8200->8000/tcp'
                """);
        Map<String, String> env = Map.of("PATH", bin + ":/usr/bin:/bin");

        Result busy = bashWith(env, "ports-free.sh", "demo-test", "3200", "8200", "3300");
        assertEquals(1, busy.exit(), busy.lines().toString());
        assertEquals(List.of(
                "Port 3200 is already used by node. Choose other ports or stop it.",
                "Port 8200 is used by demo-test itself (fine)",
                "Port 3300 is free"), busy.lines());

        assertEquals(0, bashWith(env, "ports-free.sh", "demo-test", "8200", "3300").exit());
        assertEquals(2, bashWith(env, "ports-free.sh", "demo", "3200").exit());
    }

    private static void executable(Path file, String text) throws IOException {
        Posix.assumeFileModes(file);
        Files.writeString(file, text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}
