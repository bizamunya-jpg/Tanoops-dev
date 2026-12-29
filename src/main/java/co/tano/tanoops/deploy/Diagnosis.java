package co.tano.tanoops.deploy;

import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport.Level;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * "Why is it down?": the server half of the diagnosis and how findings are explained.
 *
 * <p>The checks run in order: DNS, network, SSH login, host key (on this computer, see
 * {@code DiagnosisService}), then {@code diagnose.sh} on the server: disk, memory, Docker,
 * nginx, each environment's containers and health, and the previous boot.
 */
public final class Diagnosis {

    /** The parts of the diagnosis, in the order they run. */
    public enum Area {
        DNS("DNS"), NETWORK("Network"), SSH("SSH login"), HOST_KEY("Server identity"), SERVER("Server"),
        APP("App"), NGINX("nginx"), BOOT("Restarts");

        private final String label;

        Area(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * One finding: what was checked, what was found, and what to do about it.
     *
     * @param fix what to do, in plain language; "" for findings that are fine
     * @param evidence log lines that show it (already masked)
     */
    public record Finding(Area area, Level level, String id, String message, String fix, List<String> evidence) {

        public Finding {
            Objects.requireNonNull(area, "area");
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(message, "message");
            fix = fix == null ? "" : fix;
            evidence = List.copyOf(evidence);
        }

        public static Finding of(Area area, Level level, String id, String message, String fix) {
            return new Finding(area, level, id, message, fix, List.of());
        }

        Finding withEvidence(List<String> lines) {
            return new Finding(area, level, id, message, fix, lines);
        }
    }

    /** All findings, in the order they were checked. */
    public record Report(List<Finding> findings) {

        public Report {
            findings = List.copyOf(findings);
        }

        /** The first problem found: checks run from the network inwards, so this is the likely cause. */
        public Optional<Finding> cause() {
            return findings.stream().filter(f -> f.level() == Level.PROBLEM).findFirst();
        }

        public List<Finding> withLevel(Level level) {
            return findings.stream().filter(f -> f.level() == level).toList();
        }

        /** Plain text for copying into a message to a colleague. */
        public String text() {
            StringBuilder out = new StringBuilder();
            cause().ifPresentOrElse(c -> out.append("Likely cause: ").append(c.message()).append('\n'),
                    () -> out.append("No problem found.\n"));
            for (Finding f : findings) {
                out.append(symbol(f.level())).append(' ').append(f.area().label()).append(": ").append(f.message())
                        .append('\n');
                if (!f.fix().isEmpty()) {
                    out.append("    → ").append(f.fix()).append('\n');
                }
                for (String line : f.evidence()) {
                    out.append("    | ").append(line).append('\n');
                }
            }
            return out.toString();
        }
    }

    private Diagnosis() {
    }

    public static String symbol(Level level) {
        return switch (level) {
            case OK -> "✓";
            case WARNING -> "!";
            case PROBLEM -> "✗";
        };
    }

    /**
     * The server checks for one environment, or for all when {@code env} is null. Runs
     * with administrator rights to read Docker, nginx and the system log.
     */
    public static Step.Script step(Environment env) {
        String which = env == null ? "all" : env.name();
        return new Step.Script("Look for the cause on the server", "diagnose.sh", List.of(which), true);
    }

    /** The findings in {@code diagnose.sh}'s output, with their evidence and what to do. */
    public static List<Finding> parse(List<String> output) {
        List<Finding> findings = new ArrayList<>();
        Finding current = null;
        List<String> evidence = new ArrayList<>();
        for (String line : output) {
            if (line.startsWith("FIND ")) {
                if (current != null) {
                    findings.add(current.withEvidence(evidence));
                }
                evidence = new ArrayList<>();
                current = parseFind(line.substring(5)).orElse(null);
            } else if (line.startsWith("DETAIL ") && current != null) {
                String[] p = line.split(" ", 3);
                if (p.length >= 2 && p[1].equals(current.id())) {
                    evidence.add(p.length > 2 ? p[2] : "");
                }
            }
        }
        if (current != null) {
            findings.add(current.withEvidence(evidence));
        }
        return findings;
    }

    private static Optional<Finding> parseFind(String rest) {
        String[] p = rest.split(" ", 3);
        if (p.length < 3) {
            return Optional.empty();
        }
        Level level = switch (p[0]) {
            case "ok" -> Level.OK;
            case "warn" -> Level.WARNING;
            case "problem" -> Level.PROBLEM;
            default -> null;
        };
        if (level == null) {
            return Optional.empty();
        }
        String id = p[1];
        return Optional.of(Finding.of(area(id), level, id, p[2], level == Level.OK ? "" : fix(id)));
    }

    /** Which part of the diagnosis a server finding belongs to. */
    static Area area(String id) {
        return switch (base(id)) {
            case "nginx", "nginx-config", "site" -> Area.NGINX;
            case "setup", "paused", "last-deploy", "container", "health" -> Area.APP;
            case "boot" -> Area.BOOT;
            default -> Area.SERVER;
        };
    }

    /** What to do about a server finding, in plain language. */
    static String fix(String id) {
        String env = id.contains(":") ? id.substring(id.indexOf(':') + 1) : "the environment";
        return switch (base(id)) {
            case "disk" -> "Free some space: old Docker images are usually the culprit (docker image prune -a "
                    + "removes unused ones), or give the VPS a bigger disk in GoDaddy.";
            case "memory" -> "The server ran out of memory and Linux stopped a program. Give the VPS more memory, "
                    + "or limit how much each container may use.";
            case "docker" -> "Start Docker again (systemctl start docker as root). If it does not start, the lines "
                    + "below say why.";
            case "nginx" -> "Start nginx again (systemctl start nginx as root). If it does not start, the "
                    + "configuration usually has an error; see below.";
            case "nginx-config" -> "The lines below name the file and line with the error. Fix or remove that "
                    + "file, then reload nginx.";
            case "setup" -> "Set up " + env + " with the New app wizard, or add the existing app again.";
            case "paused" -> "Someone edited files on the server. Undo those edits (git checkout -- . in the "
                    + env + " folder, as the deploy user) and deploys start again.";
            case "last-deploy" -> "The commit that failed was not kept: the earlier version was restored. The "
                    + "deploy log below shows why it failed; push a fix.";
            case "container" -> "Open the " + env + " logs to see why it stopped (the last lines are below), then "
                    + "push a fix or deploy again.";
            case "health" -> "If the containers run but do not answer, the app may still be starting, listen on "
                    + "the wrong port, or fail on the health path. Check the " + env + " logs.";
            case "site" -> "If the site is missing from sites-enabled, link it again as root (ln -s "
                    + "/etc/nginx/sites-available/<app>-" + env + ".conf /etc/nginx/sites-enabled/), then nginx -t "
                    + "and systemctl reload nginx. Errors logged for the domain are below.";
            case "boot" -> "Containers come back by themselves after a restart only if they have a restart "
                    + "policy (restart: unless-stopped in docker-compose.yml). The errors before the restart are "
                    + "below.";
            case "watcher" -> "Start it again as root (systemctl restart tanoops-watcher); until then pushes do "
                    + "not deploy. Its last lines are below.";
            default -> "";
        };
    }

    private static String base(String id) {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(0, colon);
    }
}
