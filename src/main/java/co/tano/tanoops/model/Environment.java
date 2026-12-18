package co.tano.tanoops.model;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One environment of an app: name, branch, domains and ports; validated.
 */
public record Environment(String name, String branch, String frontendDomain, String backendDomain, Ports ports) {

    public static final List<String> NAMES = List.of("test", "staging", "prod");

    /**
     * Branch: letters, digits and . _ - / only; must not start with - or /.
     * Narrower than what git allows, so a branch name is always safe in a shell command.
     */
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._][A-Za-z0-9._/-]*");

    /**
     * Domain: two or more labels separated by dots. Each label is 1-63 letters, digits or -,
     * and does not start or end with -.
     */
    private static final Pattern DOMAIN = Pattern.compile(
            "([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");

    public Environment {
        if (!NAMES.contains(name)) {
            throw new IllegalArgumentException("Environment must be one of " + NAMES);
        }
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(frontendDomain, "frontendDomain");
        Objects.requireNonNull(backendDomain, "backendDomain");
        Objects.requireNonNull(ports, "ports");

        checkBranch(branch);
        frontendDomain = checkDomain(frontendDomain);
        backendDomain = checkDomain(backendDomain);
    }

    private static void checkBranch(String branch) {
        if (!BRANCH.matcher(branch).matches()
                || branch.contains("..")
                || branch.contains("//")
                || branch.endsWith("/")
                || branch.endsWith(".lock")) {
            throw new IllegalArgumentException("Not a valid branch name: " + branch);
        }
    }

    /** Returns the domain in lower case, or throws if it is not a plain domain name. */
    private static String checkDomain(String domain) {
        String lower = domain.toLowerCase(Locale.ROOT);
        if (lower.length() > 253 || !DOMAIN.matcher(lower).matches()) {
            throw new IllegalArgumentException("Not a valid domain: " + domain);
        }
        return lower;
    }
}
