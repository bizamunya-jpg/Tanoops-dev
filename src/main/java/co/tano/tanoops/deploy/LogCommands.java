package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.util.Shell;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Commands that read logs: an environment's containers and the deploy log.
 *
 * <p>All run as root (the user's key), read only, and follow the log until the
 * connection is closed. Lines are masked on the way in ({@code LineOutputStream}).
 */
public final class LogCommands {

    /** Lines of history shown before following. */
    public static final int TAIL = 200;

    /** A Compose service name: letters, digits, ., _ and -. */
    private static final Pattern SERVICE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,62}");

    private LogCommands() {
    }

    /** The Compose project of an environment: {@code <app>-<env>}, as deploy.sh names it. */
    public static String project(AppConfig app, Environment env) {
        return app.name() + "-" + env.name();
    }

    /** Lists the environment's Compose services, one per line. */
    public static Step.Command services(AppConfig app, Environment env) {
        return new Step.Command("List the " + env.name() + " containers",
                inCheckout(app, env, "docker compose -p " + Shell.quote(project(app, env)) + " ps -a --services"),
                true);
    }

    /** The service names from {@link #services}'s output (anything else is ignored). */
    public static List<String> parseServices(List<String> lines) {
        return lines.stream().map(String::strip).filter(l -> SERVICE.matcher(l).matches()).distinct().sorted()
                .toList();
    }

    /**
     * Follows the logs of all the environment's containers, or of one service.
     *
     * @param service a name from {@link #services}, or null for all
     */
    public static Step.Command containers(AppConfig app, Environment env, String service) {
        if (service != null && !SERVICE.matcher(service).matches()) {
            throw new IllegalArgumentException("Not a container name: " + service);
        }
        String command = "docker compose -p " + Shell.quote(project(app, env)) + " logs --follow --timestamps "
                + "--no-color --tail " + TAIL + (service == null ? "" : " " + Shell.quote(service));
        return new Step.Command(env.name() + " logs" + (service == null ? "" : " (" + service + ")"),
                inCheckout(app, env, command), true);
    }

    /** Follows the deploy log, only the lines of {@code env}. */
    public static Step.Command deployLog(Environment env) {
        String command = "tail -n " + (TAIL * 5) + " -F " + DeployPlan.DEPLOY_LOG
                + " 2>/dev/null | grep --line-buffered -E " + Shell.quote("^[^ ]+ " + env.name() + " ");
        return new Step.Command(env.name() + " deploy log", command, true);
    }

    private static String inCheckout(AppConfig app, Environment env, String command) {
        return "cd " + Shell.quote(DeployPlan.checkoutDir(app, env)) + " && " + command;
    }
}
