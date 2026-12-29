package co.tano.tanoops.scripts;

import co.tano.tanoops.Posix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.util.Resources;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * deploy.sh and the watcher against a local Git repo: deploy, rollback, pause.
 *
 * <p>GitHub is a local bare repository, {@code docker compose} is a script that records
 * its calls (and fails the build when the commit has a {@code build-fails} file), and the
 * app is a local HTTP server answering with the status code in the checkout's
 * {@code status} file, so each commit decides whether it is healthy.
 */
class DeployScriptTest {

    @TempDir
    Path dir;

    private Path origin;
    private Path work;
    private Path checkout;
    private Path state;
    private Path deployLog;
    private Path composeLog;
    private Path opt;
    private HttpServer frontend;
    private HttpServer backend;

    record Result(int exit, String output) {
    }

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
        opt = Files.createDirectories(dir.resolve("opt"));
        executable(opt.resolve("deploy.sh"), Resources.script("deploy.sh"));
        executable(opt.resolve("tanoops-watcher.sh"), Resources.script("tanoops-watcher.sh"));
        composeLog = dir.resolve("compose.log");
        executable(dir.resolve("compose"), """
                #!/usr/bin/env bash
                echo "$*" >> "$COMPOSE_LOG"
                case " $* " in
                    *" build "*) if [ -e build-fails ]; then echo "error: build failed"; exit 1; fi ;;
                esac
                exit 0
                """);
        Files.createDirectories(dir.resolve("home"));
        Path apps = dir.resolve("apps");
        checkout = apps.resolve("demo/test");
        state = apps.resolve("demo/.tanoops");
        deployLog = dir.resolve("deploy.log");

        origin = dir.resolve("origin.git");
        git(dir, "init", "--quiet", "--bare", origin.toString());
        work = dir.resolve("work");
        git(dir, "clone", "--quiet", origin.toString(), work.toString());
        git(work, "checkout", "--quiet", "-b", "develop");
        commit("200", "first");
        git(work, "push", "--quiet", "origin", "develop");
        git(work, "push", "--quiet", "origin", "develop:main");

        Files.createDirectories(checkout.getParent());
        git(dir, "clone", "--quiet", "--branch", "develop", origin.toString(), checkout.toString());
        Files.writeString(checkout.resolve(".env"), "SECRET=x\n"); // untracked, must not pause deploys

        frontend = app("/");
        backend = app("/api/health");
        Path etc = Files.createDirectories(dir.resolve("etc"));
        Files.writeString(etc.resolve("app.conf"), "APP_NAME=demo\nREPO=tano/demo\nHEALTH_PATH=/api/health\n");
        Files.writeString(etc.resolve("test.conf"), "BRANCH=develop\nFRONTEND_DOMAIN=test.demo.io\n"
                + "BACKEND_DOMAIN=api.test.demo.io\nFRONTEND_PORT=" + frontend.getAddress().getPort()
                + "\nBACKEND_PORT=" + backend.getAddress().getPort() + "\n");
    }

    @AfterEach
    void tearDown() {
        if (frontend != null) {
            frontend.stop(0);
            backend.stop(0);
        }
    }

    /** Answers with the code in the checkout's status file (read on every request). */
    private HttpServer app(String path) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            int status = 404;
            if (exchange.getRequestURI().getPath().equals(path)) {
                Path file = checkout.resolve("status");
                status = Files.exists(file) ? Integer.parseInt(Files.readString(file).strip()) : 200;
            }
            if (status / 100 == 3) {
                exchange.getResponseHeaders().add("Location", "https://example.com/");
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private Map<String, String> env() {
        return Map.ofEntries(
                Map.entry("TANOOPS_ETC", dir.resolve("etc").toString()),
                Map.entry("TANOOPS_APPS", dir.resolve("apps").toString()),
                Map.entry("TANOOPS_LOG", deployLog.toString()),
                Map.entry("TANOOPS_COMPOSE", dir.resolve("compose").toString()),
                Map.entry("TANOOPS_HEALTH_SECONDS", "0"),
                Map.entry("TANOOPS_JITTER", "0"),
                Map.entry("COMPOSE_LOG", composeLog.toString()),
                Map.entry("HOME", dir.resolve("home").toString()),
                Map.entry("GIT_CONFIG_NOSYSTEM", "1"),
                Map.entry("GIT_AUTHOR_NAME", "Test"),
                Map.entry("GIT_AUTHOR_EMAIL", "test@example.com"),
                Map.entry("GIT_COMMITTER_NAME", "Test"),
                Map.entry("GIT_COMMITTER_EMAIL", "test@example.com"));
    }

    private Result exec(Path cwd, List<String> command) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true);
        pb.environment().putAll(env());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "hung: " + command);
        return new Result(p.exitValue(), out);
    }

    private String git(Path cwd, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Result r = exec(cwd, command);
        assertEquals(0, r.exit(), String.join(" ", command) + "\n" + r.output());
        return r.output().strip();
    }

    private Result deploy(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("bash", opt.resolve("deploy.sh").toString(), "test"));
        command.addAll(List.of(args));
        return exec(dir, command);
    }

    private Result watcherRound() throws Exception {
        return exec(dir, List.of("bash", opt.resolve("tanoops-watcher.sh").toString(), "--once"));
    }

    /** Commits a status file (the app's health) to develop in the work clone; returns the sha. */
    private String commit(String status, String message, String... extraFiles) throws Exception {
        Files.writeString(work.resolve("status"), status + "\n");
        for (String f : extraFiles) {
            Files.writeString(work.resolve(f), "x\n");
        }
        Files.writeString(work.resolve(".gitignore"), ".env\n");
        git(work, "add", "-A");
        git(work, "commit", "--quiet", "--allow-empty", "-m", message);
        return git(work, "rev-parse", "HEAD");
    }

    private String push(String status, String message, String... extraFiles) throws Exception {
        String sha = commit(status, message, extraFiles);
        git(work, "push", "--quiet", "origin", "develop");
        return sha;
    }

    private String head() throws Exception {
        return git(checkout, "rev-parse", "HEAD");
    }

    private List<DeployRecord> records() throws IOException {
        if (!Files.exists(deployLog)) {
            return List.of();
        }
        return Files.readAllLines(deployLog).stream().map(DeployRecord::parse).flatMap(java.util.Optional::stream)
                .toList();
    }

    private List<String> composeCalls() throws IOException {
        return Files.exists(composeLog) ? Files.readAllLines(composeLog) : List.of();
    }

    private static void executable(Path file, String text) throws IOException {
        Files.writeString(file, text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    // ---- deploy.sh ----

    @Test
    void deploysThePushedCommit() throws Exception {
        String sha = push("200", "second");
        Result r = deploy();
        assertEquals(0, r.exit(), r.output());
        assertEquals(sha, head());
        assertEquals("develop", git(checkout, "rev-parse", "--abbrev-ref", "HEAD"));
        assertEquals(List.of("-p demo-test build", "-p demo-test up -d --remove-orphans"), composeCalls());

        DeployRecord last = records().getLast();
        assertEquals(DeployRecord.Result.DEPLOYED, last.result());
        assertEquals(sha, last.commit());
        assertEquals("test", last.environment());
        assertTrue(r.output().contains("RESULT deployed " + sha), r.output());
        assertTrue(Files.readString(checkout.resolve(".env")).contains("SECRET"), "untracked .env kept");
    }

    @Test
    void unhealthyCommitIsRolledBackAndNotRetried() throws Exception {
        String good = head();
        String bad = push("500", "broken health");
        Result r = deploy();
        assertEquals(1, r.exit(), r.output());
        assertEquals(good, head(), "back on the earlier commit");
        DeployRecord last = records().getLast();
        assertEquals(DeployRecord.Result.FAILED, last.result());
        assertEquals(bad, last.commit());
        assertTrue(last.message().contains("returned to " + good.substring(0, 7)), last.message());
        assertEquals(4, composeCalls().size(), "built and started twice: the bad one, then the good one");

        // The watcher's next run does not try the same commit again...
        int calls = composeCalls().size();
        assertEquals(4, deploy().exit());
        assertEquals(calls, composeCalls().size());
        // ...but a fix deploys.
        String fix = push("200", "fix");
        assertEquals(0, deploy().exit());
        assertEquals(fix, head());
    }

    @Test
    void redirectIsNotHealthy() throws Exception {
        String good = head();
        push("301", "redirects to https");
        assertEquals(1, deploy().exit());
        assertEquals(good, head());
    }

    @Test
    void failedBuildLeavesTheRunningVersionAlone() throws Exception {
        String good = head();
        push("200", "does not build", "build-fails");
        Result r = deploy();
        assertEquals(1, r.exit(), r.output());
        assertEquals(good, head());
        assertEquals(List.of("-p demo-test build"), composeCalls(), "containers never swapped");
        assertTrue(records().getLast().message().contains("build failed"));
    }

    @Test
    void handEditsPauseDeploysUntilUndone() throws Exception {
        Files.writeString(checkout.resolve(".gitignore"), ".env\n# edited by hand\n");
        push("200", "second");
        assertEquals(3, deploy().exit());
        assertEquals(3, deploy().exit());
        assertEquals(1, records().stream().filter(x -> x.result() == DeployRecord.Result.PAUSED).count(),
                "logged once, not every minute");
        assertTrue(composeCalls().isEmpty());

        git(checkout, "checkout", "--", ".");
        assertEquals(0, deploy().exit());
    }

    @Test
    void rollbackToAnEarlierCommitHoldsUntilTheNextPush() throws Exception {
        String first = head();
        String second = push("200", "second");
        assertEquals(0, deploy().exit());
        assertEquals(second, head());

        Result r = deploy("--to", first);
        assertEquals(0, r.exit(), r.output());
        assertEquals(first, head());
        assertEquals(DeployRecord.Result.ROLLBACK, records().getLast().result());

        int calls = composeCalls().size();
        watcherRound();
        assertEquals(first, head(), "the watcher leaves a rollback alone");
        assertEquals(calls, composeCalls().size());

        String third = push("200", "third");
        watcherRound();
        assertEquals(third, head(), "the next push deploys");
    }

    @Test
    void rollbackRefusesCommitsFromOtherBranches() throws Exception {
        git(work, "checkout", "--quiet", "-b", "other");
        String elsewhere = commit("200", "elsewhere");
        git(work, "push", "--quiet", "origin", "other");
        String before = head();
        assertEquals(1, deploy("--to", elsewhere).exit());
        assertEquals(before, head());
        assertEquals(2, deploy("--to", "not-a-sha").exit());
    }

    @Test
    void restartRunsTheSameCommitAgainWithoutFetching() throws Exception {
        String running = head();
        push("200", "not deployed yet");
        Result r = deploy("--restart");
        assertEquals(0, r.exit(), r.output());
        assertEquals(running, head(), "a restart never pulls");
        assertEquals(List.of("-p demo-test build", "-p demo-test up -d --remove-orphans"), composeCalls());
        DeployRecord last = records().getLast();
        assertEquals(DeployRecord.Result.RESTARTED, last.result());
        assertEquals(running, last.commit());
        assertTrue(last.success());
    }

    @Test
    void unhealthyAfterARestartIsReported() throws Exception {
        Files.writeString(checkout.resolve("status"), "500\n");
        Result r = deploy("--restart");
        assertEquals(1, r.exit(), r.output());
        DeployRecord last = records().getLast();
        assertEquals(DeployRecord.Result.FAILED, last.result());
        assertTrue(last.message().contains("put back the earlier values"), last.message());
    }

    @Test
    void restartCannotBeCombinedWithOtherOptions() throws Exception {
        assertEquals(2, deploy("--restart", "--force").exit());
        assertEquals(2, deploy("--restart", "--to", head()).exit());
    }

    @Test
    void checkOnlyReportsHealth() throws Exception {
        assertEquals(0, deploy("--check").exit());
        Files.writeString(checkout.resolve("status"), "503\n");
        assertEquals(1, deploy("--check").exit());
        assertFalse(Files.exists(deployLog), "a check is not a deploy");
    }

    @Test
    void missingConfigurationIsAUsageError() throws Exception {
        Files.delete(dir.resolve("etc/test.conf"));
        assertEquals(2, deploy().exit());
        assertEquals(2, exec(dir, List.of("bash", opt.resolve("deploy.sh").toString(), "qa")).exit());
    }

    // ---- watcher ----

    @Test
    void watcherDeploysOnlyWhenTheBranchMoved() throws Exception {
        Result idle = watcherRound();
        assertEquals(0, idle.exit(), idle.output());
        assertTrue(composeCalls().isEmpty(), "nothing changed: " + idle.output());

        // Another branch moves: nothing deploys.
        git(work, "checkout", "--quiet", "-b", "feature/x");
        commit("200", "feature work");
        git(work, "push", "--quiet", "origin", "feature/x");
        watcherRound();
        assertTrue(composeCalls().isEmpty());

        // The environment's branch moves: it deploys.
        git(work, "checkout", "--quiet", "develop");
        String sha = push("200", "on develop");
        Result r = watcherRound();
        assertTrue(r.output().contains("develop moved to " + sha.substring(0, 7)), r.output());
        assertEquals(sha, head());
        assertEquals(DeployRecord.Result.DEPLOYED, records().getLast().result());
    }

    @Test
    void watcherSkipsACommitThatFailed() throws Exception {
        String bad = push("500", "broken");
        watcherRound();
        int calls = composeCalls().size();
        assertEquals(4, calls);
        Result again = watcherRound();
        assertEquals(calls, composeCalls().size(), again.output());
        assertEquals(bad, records().getLast().commit());
    }

    @Test
    void watcherWaitsWhenGitHubCannotBeReached() throws Exception {
        git(checkout, "remote", "set-url", "origin", dir.resolve("missing.git").toString());
        Result r = watcherRound();
        assertEquals(0, r.exit());
        assertTrue(r.output().contains("Could not reach GitHub"), r.output());
        assertTrue(Files.notExists(state.resolve("test.skip")));
    }
}
