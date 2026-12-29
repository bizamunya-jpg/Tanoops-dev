package co.tano.tanoops.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The build check TanoOps offers as a pull request.
 */
class CiWorkflowTest {

    private static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(
            new Environment("test", "develop", "test.demo.io", "api.test.demo.io", Ports.defaultFor("test")),
            new Environment("staging", "staging", "staging.demo.io", "api.staging.demo.io",
                    Ports.defaultFor("staging")),
            new Environment("prod", "main", "demo.io", "api.demo.io", Ports.defaultFor("prod"))));

    @Test
    void buildsPullRequestsAndPushesToTestAndStaging() {
        String yaml = CiWorkflow.yaml(APP);
        assertTrue(yaml.contains("on:\n  pull_request:\n  push:\n    branches: [ \"develop\", \"staging\" ]\njobs:"),
                yaml);
        assertFalse(yaml.contains("\"main\""), "production is reached by pull request only");
        assertTrue(yaml.contains("run: docker compose build"), yaml);
        assertFalse(yaml.contains("\t"), "YAML has no tabs");
        assertEquals("main", CiWorkflow.baseBranch(APP));
    }

    @Test
    void onlyProductionMeansPullRequestsOnly() {
        AppConfig prodOnly = new AppConfig("demo", "tano/demo", "/health",
                List.of(new Environment("prod", "main", "demo.io", "api.demo.io", Ports.defaultFor("prod"))));
        String yaml = CiWorkflow.yaml(prodOnly);
        assertTrue(yaml.contains("on:\n  pull_request:\njobs:"), yaml);
    }
}
