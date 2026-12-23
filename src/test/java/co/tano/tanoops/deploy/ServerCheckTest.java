package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.deploy.ServerCheck.Status;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Parsing check-server.sh output; the setup steps.
 */
class ServerCheckTest {

    private static final List<String> FRESH_UBUNTU = List.of(
            "CHECK ok os Ubuntu 24.04.1 LTS",
            "CHECK ok systemd systemd is running",
            "CHECK ok sudo Running with administrator rights",
            "CHECK ok panel No hosting panel",
            "CHECK install docker Docker (from Docker's apt repository)",
            "CHECK install nginx nginx",
            "some noise from a login banner",
            "CHECK ok port-80 Port 80 is free",
            "CHECK warn memory 1024 MB memory; three environments fit better in 2 GB or more",
            "CHECK ok disk 40 GB free on /");

    @Test
    void parsesFindingsAndIgnoresNoise() {
        ServerCheck.Report report = ServerCheck.parse(FRESH_UBUNTU);
        assertEquals(9, report.items().size());
        assertFalse(report.blocked());
        assertTrue(report.complete());
        assertEquals(List.of("docker", "nginx"), report.withStatus(Status.INSTALL).stream().map(ServerCheck.Item::id).toList());
        assertEquals("Ubuntu 24.04.1 LTS", report.item("os").orElseThrow().message());
        assertEquals("!", report.item("memory").orElseThrow().status().symbol());
    }

    @Test
    void anyFailBlocks() {
        ServerCheck.Report report = ServerCheck.parse(List.of(
                "CHECK ok os Ubuntu 22.04.4 LTS",
                "CHECK ok sudo ok",
                "CHECK fail panel cPanel is installed; TanoOps needs a server without a hosting panel",
                "CHECK ok disk 40 GB free on /"));
        assertTrue(report.blocked());
        assertEquals("✗", report.withStatus(Status.FAIL).getFirst().status().symbol());
    }

    @Test
    void cutOffOutputIsIncomplete() {
        assertFalse(ServerCheck.parse(List.of("CHECK ok os Ubuntu 24.04 LTS")).complete());
        assertFalse(ServerCheck.parse(List.of("bash: not found")).complete());
    }

    @Test
    void oddLinesAreIgnored() {
        assertTrue(ServerCheck.parseLine("CHECK maybe os ?").isEmpty());
        assertTrue(ServerCheck.parseLine("CHECK ok").isEmpty());
        assertTrue(ServerCheck.parseLine(" CHECK ok os x").isEmpty());
        assertEquals("", ServerCheck.parseLine("CHECK ok tanoops").orElseThrow().message());
    }

    @Test
    void checkStepRunsTheBundledScriptWithAdminRights() {
        Step.Script step = ServerCheck.step();
        assertTrue(step.sudo());
        assertEquals("bash -s --", step.command());
        assertTrue(new String(step.text()).startsWith("#!/usr/bin/env bash"));
    }

    @Test
    void prepareTakesOnlyAnEd25519KeyLine() {
        String key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl tanoops-alice";
        Step.Script step = ServerSetup.prepare(key);
        assertEquals("bash -s -- '" + key + "'", step.command());
        for (String bad : new String[] {
                "ssh-rsa AAAAB3Nza tanoops-alice",
                key + "\nssh-ed25519 AAAA evil",
                key.replace("tanoops-alice", "two words"),
                "ssh-ed25519 AAAA'$(reboot)' x",
                null}) {
            assertThrows(IllegalArgumentException.class, () -> ServerSetup.prepare(bad), String.valueOf(bad));
        }
    }

    @Test
    void scriptArgumentsAreQuoted() {
        Step.Script step = new Step.Script("x", "check-server.sh", List.of("it's", "$(id)"), false);
        assertEquals("bash -s -- 'it'\\''s' '$(id)'", step.command());
    }
}
