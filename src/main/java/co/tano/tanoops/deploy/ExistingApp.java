package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads an app that TanoOps already set up from its server's configuration
 * ({@code /etc/tanoops/app.conf} and {@code /etc/tanoops/<env>.conf}), so a teammate's
 * TanoOps can show and operate it. These files hold no secrets.
 */
public final class ExistingApp {

    /** Larger configuration files are not TanoOps ones and are not read. */
    public static final int MAX_CONF = 16 * 1024;

    public static final String APP_CONF = DeployPlan.CONFIG_DIR + "/app.conf";

    private ExistingApp() {
    }

    /** {@code /etc/tanoops/<env>.conf}. */
    public static String envConf(String envName) {
        if (!Environment.NAMES.contains(envName)) {
            throw new IllegalArgumentException("Unknown environment: " + envName);
        }
        return DeployPlan.CONFIG_DIR + "/" + envName + ".conf";
    }

    /** {@code KEY=value} lines; blank lines and {@code #} comments skipped, surrounding quotes removed. */
    public static Map<String, String> parse(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq < 1) {
                continue;
            }
            String value = line.substring(eq + 1).strip();
            if (value.length() >= 2 && (value.charAt(0) == '"' || value.charAt(0) == '\'')
                    && value.charAt(value.length() - 1) == value.charAt(0)) {
                value = value.substring(1, value.length() - 1);
            }
            values.put(line.substring(0, eq).strip(), value);
        }
        return values;
    }

    /**
     * The app as its server describes it.
     *
     * @param appConf  the text of {@code app.conf}
     * @param envConfs the text of each environment's {@code .conf} that exists, by environment name
     * @throws IllegalArgumentException if a value is missing or not valid
     */
    public static AppConfig read(String appConf, Map<String, String> envConfs) {
        Map<String, String> app = parse(appConf);
        List<Environment> envs = new ArrayList<>();
        for (String name : Environment.NAMES) {
            String text = envConfs.get(name);
            if (text != null) {
                envs.add(environment(name, parse(text)));
            }
        }
        if (envs.isEmpty()) {
            throw new IllegalArgumentException("The server has no environment configuration (" + DeployPlan.CONFIG_DIR
                    + "/test.conf, staging.conf or prod.conf). Finish the setup with New app first.");
        }
        return new AppConfig(required(app, "APP_NAME", "app.conf"), required(app, "REPO", "app.conf"),
                required(app, "HEALTH_PATH", "app.conf"), envs);
    }

    private static Environment environment(String name, Map<String, String> conf) {
        String file = name + ".conf";
        return new Environment(name, required(conf, "BRANCH", file), required(conf, "FRONTEND_DOMAIN", file),
                required(conf, "BACKEND_DOMAIN", file),
                new Ports(port(conf, "FRONTEND_PORT", file), port(conf, "BACKEND_PORT", file)));
    }

    private static String required(Map<String, String> conf, String key, String file) {
        String value = conf.get(key);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException(file + " on the server has no " + key + ".");
        }
        return value;
    }

    private static int port(Map<String, String> conf, String key, String file) {
        String value = required(conf, key, file);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(file + " on the server has " + key + "=" + value
                    + ", which is not a port number.");
        }
    }
}
