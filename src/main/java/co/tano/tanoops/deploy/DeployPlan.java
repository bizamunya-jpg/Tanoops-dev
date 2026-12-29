package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.util.Resources;
import co.tano.tanoops.util.Shell;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * First deploy of one environment: clone, .env, ports, nginx, deploy.sh.
 *
 * <p>Order on a server: {@link #installTools} once (scripts and app configuration), then
 * {@link #deployKey()} and the key goes to GitHub, then {@link #firstDeploy} for each
 * environment. Every step is safe to run again.
 */
public final class DeployPlan {

    public static final String TOOLS_DIR = "/opt/tanoops";
    public static final String CONFIG_DIR = "/etc/tanoops";
    public static final String APPS_DIR = "/apps";
    public static final String DEPLOY_LOG = "/var/log/tanoops/deploy.log";
    public static final String DEPLOY_SCRIPT = TOOLS_DIR + "/deploy.sh";
    public static final String WATCHER_SCRIPT = TOOLS_DIR + "/tanoops-watcher.sh";

    /** Exit codes of {@code deploy.sh}. */
    public static final int EXIT_FAILED = 1;
    public static final int EXIT_CONFIG = 2;
    public static final int EXIT_PAUSED = 3;
    public static final int EXIT_SKIPPED = 4;

    private static final String KEY_PREFIX = "DEPLOY_KEY ";
    private static final Pattern KEY_LINE = Pattern.compile("ssh-ed25519 [A-Za-z0-9+/]+=* \\S+");

    private DeployPlan() {
    }

    /** {@code /etc/tanoops/app.conf}: read by deploy.sh, the watcher and setup-env.sh. */
    public static String appConfig(AppConfig app) {
        return "# Managed by TanoOps\n"
                + "APP_NAME=" + app.name() + "\n"
                + "REPO=" + app.repo() + "\n"
                + "HEALTH_PATH=" + app.healthPath() + "\n";
    }

    /** {@code /etc/tanoops/<env>.conf}. */
    public static String envConfig(Environment env) {
        return "# Managed by TanoOps\n"
                + "BRANCH=" + env.branch() + "\n"
                + "FRONTEND_DOMAIN=" + env.frontendDomain() + "\n"
                + "BACKEND_DOMAIN=" + env.backendDomain() + "\n"
                + "FRONTEND_PORT=" + env.ports().frontend() + "\n"
                + "BACKEND_PORT=" + env.ports().backend() + "\n";
    }

    public static String checkoutDir(AppConfig app, Environment env) {
        return APPS_DIR + "/" + app.name() + "/" + env.name();
    }

    public static String envFilePath(AppConfig app, Environment env) {
        return checkoutDir(app, env) + "/.env";
    }

    /** Once per server: TanoOps's folders, deploy.sh, the watcher script and the app configuration. */
    public static List<Step> installTools(AppConfig app) {
        return List.of(
                new Step.Command("Create the TanoOps folders",
                        "mkdir -p " + TOOLS_DIR + " " + NginxConfig.STAGING_DIR, true),
                new Step.Upload("Install deploy.sh", DEPLOY_SCRIPT, script("deploy.sh"), 0755),
                new Step.Upload("Install the watcher script", WATCHER_SCRIPT, script("tanoops-watcher.sh"), 0755),
                new Step.Upload("Save the app configuration", CONFIG_DIR + "/app.conf", utf8(appConfig(app)), 0644));
    }

    /** Creates (once) the server's read-only GitHub key and prints it; see {@link #parseDeployKey}. */
    public static Step.Script deployKey() {
        return new Step.Script("Create the server's read-only GitHub key", "deploy-key.sh", List.of(), true);
    }

    /** The public key line from {@code deploy-key.sh}'s output. */
    public static Optional<String> parseDeployKey(List<String> lines) {
        return lines.stream()
                .filter(l -> l.startsWith(KEY_PREFIX))
                .map(l -> l.substring(KEY_PREFIX.length()).strip())
                .filter(k -> KEY_LINE.matcher(k).matches())
                .reduce((first, last) -> last);
    }

    /**
     * Everything for one environment, in order: its configuration, the port check, the
     * clone, its {@code .env} (uploaded, never in a command line), the nginx site and the
     * deploy itself.
     *
     * @param envFile the rendered {@code .env} (see {@link EnvFile#render})
     */
    public static List<Step> firstDeploy(AppConfig app, Environment env, String envFile) {
        if (!app.environments().contains(env)) {
            throw new IllegalArgumentException(env.name() + " is not an environment of " + app.name());
        }
        String envPath = envFilePath(app, env);
        List<Step> steps = new ArrayList<>();
        steps.add(new Step.Upload("Save the " + env.name() + " configuration",
                CONFIG_DIR + "/" + env.name() + ".conf", utf8(envConfig(env)), 0644));
        steps.add(new Step.Script("Check that ports " + env.ports().frontend() + " and " + env.ports().backend()
                + " are free", "ports-free.sh", List.of(NginxConfig.siteName(app, env),
                Integer.toString(env.ports().frontend()), Integer.toString(env.ports().backend())), true));
        steps.add(new Step.Script("Clone " + app.repo() + " (" + env.branch() + ")", "setup-env.sh",
                List.of(env.name()), true));
        steps.add(new Step.Upload("Upload the " + env.name() + " .env", envPath, utf8(envFile), 0600));
        steps.add(new Step.Command("Give the .env to the deploy account",
                "chown deploy:deploy " + Shell.quote(envPath) + " && chmod 600 " + Shell.quote(envPath), true));
        steps.addAll(NginxConfig.install(app, env));
        steps.add(deploy(env, true));
        return steps;
    }

    /**
     * Runs {@code deploy.sh} as the deploy account.
     *
     * @param force deploy even if this commit failed before
     */
    public static Step.Command deploy(Environment env, boolean force) {
        return deployCommand("Build, start and health-check " + env.name(), env.name(), force ? " --force" : "");
    }

    /** Builds and starts the checked-out commit again (new .env values or settings), then health-checks it. */
    public static Step.Command restart(Environment env) {
        return deployCommand("Restart " + env.name() + " and check its health", env.name(), " --restart");
    }

    static Step.Command deployCommand(String label, String envName, String options) {
        return new Step.Command(label, "sudo -n -u deploy -H " + DEPLOY_SCRIPT + " " + Shell.quote(envName) + options,
                true);
    }

    private static byte[] script(String name) {
        return utf8(Resources.script(name));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
