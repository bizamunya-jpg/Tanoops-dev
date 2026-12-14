package co.tano.tanoops.model;

import java.util.List;
import java.util.Objects;

/**
 * One environment of an app: name, branch, domains and ports; validated.
 */
public record Environment(String name, String branch, String frontendDomain, String backendDomain, Ports ports) {

    public static final List<String> NAMES = List.of("test", "staging", "prod");

    public Environment {
        if (!NAMES.contains(name)) {
            throw new IllegalArgumentException("Environment must be one of " + NAMES);
        }
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(frontendDomain, "frontendDomain");
        Objects.requireNonNull(backendDomain, "backendDomain");
        Objects.requireNonNull(ports, "ports");
        // TODO validate branch and domain syntax
    }
}
