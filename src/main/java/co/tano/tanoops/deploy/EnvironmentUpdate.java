package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.util.Shell;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Changes to one environment that is already running: new {@code .env} values, or a new
 * branch, domains or ports. Only that environment is touched and restarted.
 */
public final class EnvironmentUpdate {

    /** Where certbot keeps an environment's certificate (named after the site). */
    public static final String CERTS_DIR = "/etc/letsencrypt/live";

    private EnvironmentUpdate() {
    }

    /** What differs between the environment as it is and as it will be. */
    public record Change(boolean branch, boolean domains, boolean ports) {

        public static Change between(Environment before, Environment after) {
            if (!before.name().equals(after.name())) {
                throw new IllegalArgumentException("Not the same environment: " + before.name() + ", " + after.name());
            }
            return new Change(!before.branch().equals(after.branch()),
                    !before.frontendDomain().equals(after.frontendDomain())
                            || !before.backendDomain().equals(after.backendDomain()),
                    !before.ports().equals(after.ports()));
        }

        public boolean any() {
            return branch || domains || ports;
        }
    }

    /** Uploads the new {@code .env} (mode 600, never in a command line) and restarts the environment. */
    public static List<Step> values(AppConfig app, Environment env, String envFile) {
        List<Step> steps = new ArrayList<>(envFileSteps(app, env, envFile));
        steps.add(DeployPlan.restart(env));
        return steps;
    }

    /**
     * Everything for a new branch, domains or ports, except HTTPS (see {@link #hasCertificate}):
     * the port check (if the ports change), the environment's configuration, its
     * {@code .env} with TanoOps's values updated, the nginx site, then a deploy of the new
     * branch or a restart.
     *
     * @param app the app with the environment already changed
     * @param envFile the rendered {@code .env} for the changed environment
     */
    public static List<Step> settings(AppConfig app, Environment before, Environment after, String envFile) {
        Change change = Change.between(before, after);
        if (!app.environments().contains(after)) {
            throw new IllegalArgumentException("The app does not have the changed " + after.name());
        }
        List<Step> steps = new ArrayList<>();
        if (change.ports()) {
            steps.add(new Step.Script("Check that ports " + after.ports().frontend() + " and "
                    + after.ports().backend() + " are free", "ports-free.sh", List.of(NginxConfig.siteName(app, after),
                    Integer.toString(after.ports().frontend()), Integer.toString(after.ports().backend())), true));
        }
        steps.add(new Step.Upload("Save the " + after.name() + " configuration",
                DeployPlan.CONFIG_DIR + "/" + after.name() + ".conf",
                DeployPlan.envConfig(after).getBytes(StandardCharsets.UTF_8), 0644));
        steps.addAll(envFileSteps(app, after, envFile));
        steps.addAll(NginxConfig.install(app, after));
        return steps;
    }

    /** The last step of a settings change: deploy the new branch, or restart on the same commit. */
    public static Step.Command apply(Environment before, Environment after) {
        return Change.between(before, after).branch() ? DeployPlan.deploy(after, true) : DeployPlan.restart(after);
    }

    /** Exits 0 if the environment has an HTTPS certificate (so it must be put back after nginx changes). */
    public static Step.Command hasCertificate(AppConfig app, Environment env) {
        return new Step.Command("Look for the " + env.name() + " HTTPS certificate",
                "test -e " + Shell.quote(CERTS_DIR + "/" + NginxConfig.siteName(app, env) + "/cert.pem"), true);
    }

    private static List<Step> envFileSteps(AppConfig app, Environment env, String envFile) {
        String path = DeployPlan.envFilePath(app, env);
        return List.of(
                new Step.Upload("Upload the " + env.name() + " .env", path, envFile.getBytes(StandardCharsets.UTF_8),
                        0600),
                new Step.Command("Give the .env to the deploy account",
                        "chown deploy:deploy " + Shell.quote(path) + " && chmod 600 " + Shell.quote(path), true));
    }
}
