package co.tano.tanoops.model;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What one server reported: the machine, each environment, and the health check items
 * (disk, memory, out-of-memory kills, crashed containers, SSL expiry, failed SSH logins,
 * pending security updates).
 */
public record HealthReport(String server, Instant checked, Machine machine, List<EnvironmentStatus> environments,
        List<Item> items) {

    public enum Level { OK, WARNING, PROBLEM }

    /** One health check finding; {@code name} is an id such as {@code disk} or {@code ssl:prod}. */
    public record Item(String name, Level level, String detail) {
        public Item {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(level, "level");
            detail = detail == null ? "" : detail;
        }
    }

    /** CPU, memory, disk and uptime; -1 where the server did not say. */
    public record Machine(int cpuPercent, int cpus, long memUsedMb, long memTotalMb, int diskUsedPercent,
            long diskFreeMb, long uptimeSeconds) {

        public static final Machine UNKNOWN = new Machine(-1, -1, -1, -1, -1, -1, -1);

        /** Used memory in percent, or -1. */
        public int memPercent() {
            return memTotalMb > 0 && memUsedMb >= 0 ? (int) (memUsedMb * 100 / memTotalMb) : -1;
        }
    }

    /** One running container of an environment ({@code docker ps} state and status). */
    public record Container(String name, String state, String status) {

        public boolean running() {
            return "running".equals(state);
        }

        /** Running, or a one-off job that finished without error. */
        public boolean ok() {
            return running() ? !status.contains("(unhealthy)") : status.startsWith("Exited (0)");
        }
    }

    /** How an environment answered its health check. */
    public enum Health {
        /** Frontend and backend both answered 2xx. */
        HEALTHY,
        /** At least one did not (no answer, redirect or error). */
        DOWN,
        /** Not checked (not set up, or curl missing). */
        UNKNOWN
    }

    public enum State {
        READY, PAUSED, ROLLED_BACK, NOT_SET_UP;

        /** The word {@code status.sh} prints: ready, paused, rolled-back, not-set-up. */
        public static State parse(String word) {
            return switch (word) {
                case "ready" -> READY;
                case "paused" -> PAUSED;
                case "rolled-back" -> ROLLED_BACK;
                default -> NOT_SET_UP;
            };
        }
    }

    /**
     * One environment: what is checked out, whether deploys are paused, the HTTP codes of
     * frontend and backend (-1 if not checked), the newest deploy and the containers.
     */
    public record EnvironmentStatus(String name, String branch, String commit, String subject, State state,
            int frontendCode, int backendCode, DeployRecord lastDeploy, List<Container> containers) {

        public EnvironmentStatus {
            Objects.requireNonNull(name, "name");
            subject = subject == null ? "" : subject;
            containers = List.copyOf(containers);
        }

        /** Not on the server yet. */
        public static EnvironmentStatus notSetUp(String name) {
            return new EnvironmentStatus(name, null, null, "", State.NOT_SET_UP, -1, -1, null, List.of());
        }

        public Health health() {
            if (state == State.NOT_SET_UP || frontendCode < 0 || backendCode < 0) {
                return Health.UNKNOWN;
            }
            return ok(frontendCode) && ok(backendCode) ? Health.HEALTHY : Health.DOWN;
        }

        public Optional<DeployRecord> last() {
            return Optional.ofNullable(lastDeploy);
        }

        /** The commit's first 7 characters, or "" if unknown. */
        public String shortCommit() {
            return commit == null ? "" : commit.substring(0, Math.min(7, commit.length()));
        }

        private static boolean ok(int code) {
            return code >= 200 && code < 300;
        }
    }

    public HealthReport {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(checked, "checked");
        machine = machine == null ? Machine.UNKNOWN : machine;
        environments = List.copyOf(environments);
        items = List.copyOf(items);
    }

    /** The environment's status; "not set up" if the server did not report it. */
    public EnvironmentStatus environment(String name) {
        return environments.stream().filter(e -> e.name().equals(name)).findFirst()
                .orElseGet(() -> EnvironmentStatus.notSetUp(name));
    }

    /** The items that need attention, problems first. */
    public List<Item> attention() {
        return items.stream().filter(i -> i.level() != Level.OK)
                .sorted(Comparator.comparing(Item::level).reversed()).toList();
    }

    /** The worst level of any item. */
    public Level worst() {
        return items.stream().map(Item::level).max(Comparator.naturalOrder()).orElse(Level.OK);
    }
}
