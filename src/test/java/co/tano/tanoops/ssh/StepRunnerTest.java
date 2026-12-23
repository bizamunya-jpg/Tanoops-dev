package co.tano.tanoops.ssh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.util.Resources;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * How steps become SSH commands: sudo only when not root; scripts travel on stdin.
 */
class StepRunnerTest {

    @TempDir
    Path dir;

    @Test
    void sudoWrapsOnlyForNonRootUsers() {
        assertEquals("ls /root", StepRunner.asUser("ls /root", true, "root"));
        assertEquals("ls", StepRunner.asUser("ls", false, "deploy"));
        assertEquals("sudo -n bash -c 'echo '\\''hi'\\'' > /etc/x'",
                StepRunner.asUser("echo 'hi' > /etc/x", true, "deploy"));
    }

    @Test
    void scriptArrivesOnStdinWithItsArguments() throws IOException {
        List<String> received = new CopyOnWriteArrayList<>();
        try (TestSshServer server = new TestSshServer(null)) {
            server.onScript((script, args, out) -> {
                received.add(script);
                received.add(args.toString());
                out.println("done");
                return 3;
            });
            HostKeyStore hostKeys = new HostKeyStore(dir.resolve("known_hosts"));
            hostKeys.trust("localhost", server.port(), HostKeyStore.fingerprint(server.hostKey()));
            try (SshService ssh = new SshService(hostKeys);
                    SshConnection c = ssh.connect("localhost", server.port(), TestSshServer.USER,
                            TestSshServer.PASSWORD.toCharArray())) {
                List<String> out = new CopyOnWriteArrayList<>();
                Step.Script step = new Step.Script("x", "check-server.sh", List.of("a b", "it's"), true);
                int exit = new StepRunner(new SftpUploader()).run(c, "root", step, out::add, Duration.ofSeconds(10));
                assertEquals(3, exit);
                assertEquals(List.of("done"), out);
            }
            assertEquals(List.of("bash -s -- 'a b' 'it'\\''s'"), server.commands());
        }
        assertEquals(Resources.script("check-server.sh"), received.get(0));
        assertEquals("[a b, it's]", received.get(1));
    }
}
