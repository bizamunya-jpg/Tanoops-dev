package co.tano.tanoops.scripts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.tano.tanoops.deploy.ServerCheck;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
        Path file = dir.resolve("script.sh");
        Files.writeString(file, Resources.script(script));
        List<String> command = new java.util.ArrayList<>(List.of("bash", file.toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "script hung");
        return new Result(p.exitValue(), out.lines().toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"check-server.sh", "prepare-server.sh", "disable-password-login.sh", "deploy.sh",
            "nginx-site.sh", "ports-free.sh", "tanoops-watcher.sh"})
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
}
