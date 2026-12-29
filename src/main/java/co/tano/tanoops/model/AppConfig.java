package co.tano.tanoops.model;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An app: name, repository, health path and its environments; refuses duplicate ports.
 */
public record AppConfig(String name, String repo, String healthPath, List<Environment> environments) {

    /**
     * App name: used for folders, Docker containers and nginx files on the server.
     * Lower-case letter first, then lower-case letters, digits or -, not ending in -; 2-40 characters.
     */
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,38}[a-z0-9]");

    /** GitHub repository {@code owner/name}. */
    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9-]+/[A-Za-z0-9._-]+");

    /** Health path: starts with /, then URL-safe characters only. */
    private static final Pattern HEALTH_PATH = Pattern.compile("/[A-Za-z0-9._~/-]*");

    public AppConfig {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(healthPath, "healthPath");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "App name must be 2-40 lower-case letters, digits or -, starting with a letter: " + name);
        }
        if (!REPO.matcher(repo).matches() || repo.endsWith(".git")) {
            throw new IllegalArgumentException("Repository must look like owner/name: " + repo);
        }
        if (!HEALTH_PATH.matcher(healthPath).matches()) {
            throw new IllegalArgumentException("Health path must start with / and contain no spaces: " + healthPath);
        }
        environments = List.copyOf(environments);
        Set<Integer> used = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (Environment env : environments) {
            if (!names.add(env.name())) {
                throw new IllegalArgumentException("Environment listed twice: " + env.name());
            }
            if (!used.add(env.ports().frontend()) || !used.add(env.ports().backend())) {
                throw new IllegalArgumentException("Port used twice in " + env.name());
            }
        }
    }

    /** The environment called {@code name}, if this app has it. */
    public Optional<Environment> environment(String name) {
        return environments.stream().filter(e -> e.name().equals(name)).findFirst();
    }

    /** {@code git@github.com:owner/name.git}. */
    public String sshUrl() {
        return "git@github.com:" + repo + ".git";
    }
}
