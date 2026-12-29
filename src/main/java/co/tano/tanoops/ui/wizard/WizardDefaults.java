package co.tano.tanoops.ui.wizard;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Suggestions the wizard fills in: repository from a link, app name, branches, domains.
 * Pure functions; the models still validate whatever the person ends up typing.
 */
public final class WizardDefaults {

    private static final Pattern REPO = Pattern.compile(
            "(?:https?://github\\.com/|git@github\\.com:|ssh://git@github\\.com/|github\\.com/)?"
                    + "([A-Za-z0-9-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?");

    private WizardDefaults() {
    }

    /** {@code owner/name} from {@code owner/name}, a GitHub web link or a clone URL. */
    public static Optional<String> repo(String input) {
        if (input == null) {
            return Optional.empty();
        }
        String text = input.strip();
        // Links to a page inside the repository: keep owner/name only.
        Matcher web = Pattern.compile("https?://github\\.com/([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)/.*").matcher(text);
        if (web.matches()) {
            text = web.group(1) + "/" + web.group(2);
        }
        Matcher m = REPO.matcher(text);
        return m.matches() ? Optional.of(m.group(1) + "/" + m.group(2)) : Optional.empty();
    }

    /**
     * An app name from the repository name: lower case, other characters become {@code -},
     * a letter first, at most 40 characters.
     */
    public static String appName(String repo) {
        String name = repo.contains("/") ? repo.substring(repo.indexOf('/') + 1) : repo;
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^[^a-z]+", "");
        if (s.length() > 40) {
            s = s.substring(0, 40);
        }
        s = s.replaceAll("-+$", "");
        return s.length() >= 2 ? s : "app" + s;
    }

    /** test → develop, staging → staging, prod → main. */
    public static String branch(String environment) {
        return switch (environment) {
            case "test" -> "develop";
            case "staging" -> "staging";
            case "prod" -> "main";
            default -> throw new IllegalArgumentException(environment);
        };
    }

    /** prod: {@code myapp.co.zw}; others: {@code <env>.myapp.co.zw}. */
    public static String frontendDomain(String environment, String baseDomain) {
        String base = baseDomain.strip().toLowerCase(Locale.ROOT);
        return "prod".equals(environment) ? base : environment + "." + base;
    }

    /** {@code api.} + the frontend domain. */
    public static String backendDomain(String environment, String baseDomain) {
        return "api." + frontendDomain(environment, baseDomain);
    }

    /** Names that probably hold secrets get a hidden field. */
    public static boolean looksSecret(String variable) {
        String v = variable.toUpperCase(Locale.ROOT);
        return v.contains("SECRET") || v.contains("PASSWORD") || v.contains("PASS") || v.contains("TOKEN")
                || v.endsWith("KEY") || v.contains("PRIVATE") || (v.contains("DATABASE") && v.contains("URL"));
    }
}
