package co.tano.tanoops.deploy;

import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.HealthReport.Container;
import co.tano.tanoops.model.HealthReport.EnvironmentStatus;
import co.tano.tanoops.model.HealthReport.Item;
import co.tano.tanoops.model.HealthReport.Level;
import co.tano.tanoops.model.HealthReport.Machine;
import co.tano.tanoops.model.HealthReport.State;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Runs the read-only status script and reads its results (dashboard and health check).
 *
 * <p>{@code status.sh} prints {@code STAT}, {@code ENV}, {@code HEALTH}, {@code CONTAINER},
 * {@code DEPLOY} and {@code ITEM} lines; other output is ignored.
 */
public final class StatusCheck {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{7,40}");
    private static final Pattern CODE = Pattern.compile("[0-9]{3}");

    private StatusCheck() {
    }

    /** Administrator rights, to read the kernel log and Docker. */
    public static Step.Script step() {
        return new Step.Script("Read the server status", "status.sh", List.of(), true);
    }

    public static HealthReport parse(String server, Instant checked, List<String> output) {
        Map<String, Long> stats = new HashMap<>();
        Map<String, EnvBuilder> envs = new LinkedHashMap<>();
        List<Item> items = new ArrayList<>();
        for (String line : output) {
            String[] p = line.split(" ", 2);
            if (p.length < 2) {
                continue;
            }
            String rest = p[1];
            switch (p[0]) {
                case "STAT" -> stat(rest, stats);
                case "ENV" -> env(rest, envs);
                case "HEALTH" -> health(rest, envs);
                case "CONTAINER" -> container(rest, envs);
                case "DEPLOY" -> DeployRecord.parse(rest).ifPresent(r -> {
                    EnvBuilder b = envs.get(r.environment());
                    if (b != null) {
                        b.last = r;
                    }
                });
                case "ITEM" -> item(rest).ifPresent(items::add);
                default -> { }
            }
        }
        Machine machine = new Machine(
                (int) get(stats, "cpu"), (int) get(stats, "cpus"), get(stats, "mem.used"), get(stats, "mem.total"),
                (int) get(stats, "disk.used"), get(stats, "disk.free"), get(stats, "uptime"));
        return new HealthReport(server, checked, machine, envs.values().stream().map(EnvBuilder::build).toList(),
                items);
    }

    private static long get(Map<String, Long> stats, String key) {
        return stats.getOrDefault(key, -1L);
    }

    private static final class EnvBuilder {
        final String name;
        String branch;
        String commit;
        String subject = "";
        State state = State.READY;
        int front = -1;
        int back = -1;
        DeployRecord last;
        final List<Container> containers = new ArrayList<>();

        EnvBuilder(String name) {
            this.name = name;
        }

        EnvironmentStatus build() {
            return new EnvironmentStatus(name, branch, commit, subject, state, front, back, last, containers);
        }
    }

    private static void stat(String rest, Map<String, Long> stats) {
        String[] p = rest.split(" ");
        try {
            switch (p[0]) {
                case "cpu", "cpus", "uptime" -> stats.put(p[0], Long.parseLong(p[1]));
                case "mem" -> {
                    stats.put("mem.used", Long.parseLong(p[1]));
                    stats.put("mem.total", Long.parseLong(p[2]));
                }
                case "disk" -> {
                    stats.put("disk.used", Long.parseLong(p[1]));
                    stats.put("disk.free", Long.parseLong(p[2]));
                }
                default -> { }
            }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            // A garbled line: leave that value unknown.
        }
    }

    private static void env(String rest, Map<String, EnvBuilder> envs) {
        String[] p = rest.split(" ", 5);
        if (p.length < 4 || !Environment.NAMES.contains(p[0])) {
            return;
        }
        EnvBuilder b = envs.computeIfAbsent(p[0], EnvBuilder::new);
        b.branch = p[1];
        b.commit = COMMIT.matcher(p[2]).matches() ? p[2] : null;
        b.state = State.parse(p[3]);
        b.subject = p.length > 4 ? p[4] : "";
    }

    private static void health(String rest, Map<String, EnvBuilder> envs) {
        String[] p = rest.split(" ");
        EnvBuilder b = envs.get(p[0]);
        if (b == null || p.length < 3 || !CODE.matcher(p[1]).matches() || !CODE.matcher(p[2]).matches()) {
            return;
        }
        b.front = Integer.parseInt(p[1]);
        b.back = Integer.parseInt(p[2]);
    }

    private static void container(String rest, Map<String, EnvBuilder> envs) {
        String[] p = rest.split(" ", 4);
        EnvBuilder b = envs.get(p[0]);
        if (b != null && p.length >= 3) {
            b.containers.add(new Container(p[1], p[2], p.length > 3 ? p[3] : ""));
        }
    }

    static Optional<Item> item(String rest) {
        String[] p = rest.split(" ", 3);
        if (p.length < 2) {
            return Optional.empty();
        }
        Level level = switch (p[0]) {
            case "ok" -> Level.OK;
            case "warn" -> Level.WARNING;
            case "problem" -> Level.PROBLEM;
            default -> null;
        };
        return level == null ? Optional.empty()
                : Optional.of(new Item(p[1], level, p.length > 2 ? p[2] : ""));
    }
}
