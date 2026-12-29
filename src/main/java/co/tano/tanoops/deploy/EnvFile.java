package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Reads .env.example, finds missing variables and merges TanoOps values.
 *
 * <p>The written file follows the Docker Compose {@code .env} rules: plain values as they
 * are, others in single quotes (literal), and values containing {@code '} or a line
 * break in double quotes with {@code \\ \" \$ \n} escapes.
 */
public final class EnvFile {

    /** Added by TanoOps to every environment; a value entered for one of these is replaced. */
    public static final List<String> RESERVED = List.of("APP_NAME", "APP_ENV", "APP_DOMAIN", "API_DOMAIN",
            "FRONTEND_PORT", "BACKEND_PORT", "COMPOSE_PROJECT_NAME");

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_./:@,+=%-]*");

    private EnvFile() {
    }

    /**
     * {@code KEY=value} pairs in file order: comments and blank lines skipped, an
     * {@code export } prefix allowed, quotes removed. Lines that are not assignments are ignored.
     */
    public static Map<String, String> parse(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String raw : text.replace("\r\n", "\n").split("\n", -1)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("export ")) {
                line = line.substring("export ".length()).strip();
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = line.substring(0, eq).strip();
            if (NAME.matcher(name).matches()) {
                values.put(name, unquote(line.substring(eq + 1).strip()));
            }
        }
        return values;
    }

    /** Variable names from {@code .env.example} that the person fills in (TanoOps's own left out). */
    public static List<String> names(String example) {
        return parse(example).keySet().stream().filter(n -> !RESERVED.contains(n)).toList();
    }

    /** Names that have no value (absent or blank) in {@code values}. */
    public static List<String> missing(List<String> names, Map<String, String> values) {
        return names.stream().filter(n -> {
            String v = values.get(n);
            return v == null || v.isBlank();
        }).toList();
    }

    /** TanoOps's variables for one environment. */
    public static Map<String, String> tanoOpsValues(AppConfig app, Environment env) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("APP_NAME", app.name());
        values.put("APP_ENV", env.name());
        values.put("APP_DOMAIN", env.frontendDomain());
        values.put("API_DOMAIN", env.backendDomain());
        values.put("FRONTEND_PORT", Integer.toString(env.ports().frontend()));
        values.put("BACKEND_PORT", Integer.toString(env.ports().backend()));
        values.put("COMPOSE_PROJECT_NAME", app.name() + "-" + env.name());
        return values;
    }

    /** The {@code .env} text: the person's values in their order, then TanoOps's. */
    public static String render(AppConfig app, Environment env, Map<String, String> values) {
        StringBuilder text = new StringBuilder()
                .append("# Written by TanoOps for ").append(app.name()).append(' ').append(env.name())
                .append(". Change values in TanoOps; edits here are replaced.\n");
        values.forEach((name, value) -> {
            if (!RESERVED.contains(name)) {
                line(text, name, value);
            }
        });
        text.append("\n# Added by TanoOps\n");
        tanoOpsValues(app, env).forEach((name, value) -> line(text, name, value));
        return text.toString();
    }

    private static void line(StringBuilder text, String name, String value) {
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a valid variable name: " + name);
        }
        text.append(name).append('=').append(encode(Objects.requireNonNull(value, name))).append('\n');
    }

    /** One value in .env syntax. */
    static String encode(String value) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("A value cannot contain a NUL character");
        }
        String v = value.replace("\r\n", "\n").replace('\r', '\n');
        if (PLAIN.matcher(v).matches()) {
            return v;
        }
        if (v.indexOf('\'') < 0 && v.indexOf('\n') < 0) {
            return "'" + v + "'";
        }
        StringBuilder out = new StringBuilder("\"");
        for (char c : v.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '$' -> out.append("\\$");
                case '\n' -> out.append("\\n");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1);
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            String inner = value.substring(1, value.length() - 1);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(++i);
                    out.append(next == 'n' ? '\n' : next);
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
        // Unquoted: a " #" starts a comment.
        int comment = value.indexOf(" #");
        return (comment >= 0 ? value.substring(0, comment) : value).strip();
    }

    /** For a form: the names, then any extra names already in {@code values}. */
    public static List<String> formNames(String example, Map<String, String> values) {
        List<String> names = new ArrayList<>(names(example));
        values.keySet().stream().filter(n -> !names.contains(n) && !RESERVED.contains(n)).forEach(names::add);
        return names;
    }
}
