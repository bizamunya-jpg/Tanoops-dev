package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.BashSyntax;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Commands that read container and deploy logs.
 */
class LogCommandsTest {

    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST));

    @Test
    void containerLogsFollowTheEnvironmentsComposeProject() throws Exception {
        String all = LogCommands.containers(APP, TEST, null).command();
        assertEquals("cd '/apps/demo/test' && docker compose -p 'demo-test' logs --follow --timestamps --no-color "
                + "--tail 200", all);
        String one = LogCommands.containers(APP, TEST, "backend").command();
        assertTrue(one.endsWith("--tail 200 'backend'"), one);
        BashSyntax.assertValid(all);
        BashSyntax.assertValid(one);
    }

    @Test
    void refusesServiceNamesThatAreNotNames() {
        for (String bad : List.of("", "a b", "x;rm -rf /", "$(id)", "-f", "../x")) {
            assertThrows(IllegalArgumentException.class, () -> LogCommands.containers(APP, TEST, bad), bad);
        }
    }

    @Test
    void deployLogShowsOnlyTheEnvironmentsLines() throws Exception {
        String command = LogCommands.deployLog(TEST).command();
        assertTrue(command.startsWith("tail -n 1000 -F /var/log/tanoops/deploy.log"), command);
        assertTrue(command.contains("grep --line-buffered -E '^[^ ]+ test '"), command);
        BashSyntax.assertValid(command);
    }

    @Test
    void servicesAreReadFromOutput() throws Exception {
        assertEquals(List.of("backend", "frontend"), LogCommands.parseServices(List.of("frontend", " backend ",
                "frontend", "WARN[0000] some warning text", "")));
        BashSyntax.assertValid(LogCommands.services(APP, TEST).command());
    }
}
