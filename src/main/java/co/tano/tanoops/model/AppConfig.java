package co.tano.tanoops.model;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * An app: name, repository, health path and its environments; refuses duplicate ports.
 */
public record AppConfig(String name, String repo, String healthPath, List<Environment> environments) {

    public AppConfig {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(healthPath, "healthPath");
        environments = List.copyOf(environments);
        Set<Integer> used = new HashSet<>();
        for (Environment env : environments) {
            if (!used.add(env.ports().frontend()) || !used.add(env.ports().backend())) {
                throw new IllegalArgumentException("Port used twice in " + env.name());
            }
        }
        // TODO validate name and health path syntax
    }
}
