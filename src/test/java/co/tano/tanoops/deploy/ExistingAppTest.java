package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** An app is read back from the configuration files TanoOps wrote on its server. */
class ExistingAppTest {

    private static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    private static final Environment PROD = new Environment("prod", "main", "demo.io", "api.demo.io",
            new Ports(3005, 8005));
    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/api/health", List.of(TEST, PROD));

    @Test
    void whatTanoOpsWritesIsReadBackAsTheSameApp() {
        Map<String, String> envs = new LinkedHashMap<>();
        envs.put("prod", DeployPlan.envConfig(PROD));
        envs.put("test", DeployPlan.envConfig(TEST));
        AppConfig read = ExistingApp.read(DeployPlan.appConfig(APP), envs);
        assertEquals(APP, read, "environments in the usual order, whatever order they were read in");
    }

    @Test
    void quotesCommentsAndBlankLinesAreHandled() {
        Map<String, String> conf = ExistingApp.parse("# Managed by TanoOps\r\n\nAPP_NAME=\"demo\"\n REPO = 'tano/demo'\n"
                + "junk line\n=x\nHEALTH_PATH=/h=1\n");
        assertEquals(Map.of("APP_NAME", "demo", "REPO", "tano/demo", "HEALTH_PATH", "/h=1"), conf);
    }

    @Test
    void missingOrBadValuesAreExplained() {
        String app = DeployPlan.appConfig(APP);
        IllegalArgumentException noEnv = assertThrows(IllegalArgumentException.class,
                () -> ExistingApp.read(app, Map.of()));
        assertTrue(noEnv.getMessage().contains("no environment configuration"), noEnv.getMessage());

        IllegalArgumentException noRepo = assertThrows(IllegalArgumentException.class,
                () -> ExistingApp.read("APP_NAME=demo\nHEALTH_PATH=/h\n", Map.of("test", DeployPlan.envConfig(TEST))));
        assertEquals("app.conf on the server has no REPO.", noRepo.getMessage());

        IllegalArgumentException badPort = assertThrows(IllegalArgumentException.class, () -> ExistingApp.read(app,
                Map.of("test", DeployPlan.envConfig(TEST).replace("FRONTEND_PORT=3200", "FRONTEND_PORT=abc"))));
        assertTrue(badPort.getMessage().contains("test.conf") && badPort.getMessage().contains("not a port"),
                badPort.getMessage());

        // A value that could reach a shell is refused by the model, as everywhere else.
        assertThrows(IllegalArgumentException.class, () -> ExistingApp.read(app,
                Map.of("test", DeployPlan.envConfig(TEST).replace("BRANCH=develop", "BRANCH=dev;rm -rf /"))));
        assertThrows(IllegalArgumentException.class, () -> ExistingApp.envConf("../etc/passwd"));
        assertEquals("/etc/tanoops/staging.conf", ExistingApp.envConf("staging"));
    }
}
