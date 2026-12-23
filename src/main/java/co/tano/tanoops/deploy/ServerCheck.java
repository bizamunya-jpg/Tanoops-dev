package co.tano.tanoops.deploy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Runs the read-only server check and parses its results.
 *
 * <p>{@code check-server.sh} prints {@code CHECK <status> <id> <message>} lines; other
 * output is ignored.
 */
public final class ServerCheck {

    private ServerCheck() {
    }

    /** How the wizard shows a finding: ✓ ready, + will be installed, ! worth knowing, ✗ must be fixed. */
    public enum Status {
        OK("✓"), INSTALL("+"), WARN("!"), FAIL("✗");

        private final String symbol;

        Status(String symbol) {
            this.symbol = symbol;
        }

        public String symbol() {
            return symbol;
        }
    }

    public record Item(Status status, String id, String message) {
    }

    /** All findings of one check. */
    public record Report(List<Item> items) {

        public Report {
            items = List.copyOf(items);
        }

        /** True if any item must be fixed before preparing the server. */
        public boolean blocked() {
            return items.stream().anyMatch(i -> i.status() == Status.FAIL);
        }

        public List<Item> withStatus(Status status) {
            return items.stream().filter(i -> i.status() == status).toList();
        }

        public Optional<Item> item(String id) {
            return items.stream().filter(i -> i.id().equals(id)).findFirst();
        }

        /** A script that printed nothing usable (wrong shell, cut off) is not a passed check. */
        public boolean complete() {
            return item("os").isPresent() && item("sudo").isPresent() && item("disk").isPresent();
        }
    }

    /** The check runs with administrator rights so it can see which programs hold ports 80/443. */
    public static Step.Script step() {
        return new Step.Script("Check the server (read-only)", "check-server.sh", List.of(), true);
    }

    public static Report parse(List<String> output) {
        List<Item> items = new ArrayList<>();
        for (String line : output) {
            parseLine(line).ifPresent(items::add);
        }
        return new Report(items);
    }

    static Optional<Item> parseLine(String line) {
        if (!line.startsWith("CHECK ")) {
            return Optional.empty();
        }
        String[] parts = line.split(" ", 4);
        if (parts.length < 3) {
            return Optional.empty();
        }
        Status status;
        try {
            status = Status.valueOf(parts[1].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.of(new Item(status, parts[2], parts.length > 3 ? parts[3].strip() : ""));
    }
}
