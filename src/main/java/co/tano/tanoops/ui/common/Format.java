package co.tano.tanoops.ui.common;

import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.HealthReport;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Short texts for screens: times, sizes, environment names and statuses.
 */
public final class Format {

    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("d MMM HH:mm")
            .withZone(ZoneId.systemDefault());

    private Format() {
    }

    /** "just now", "5 min ago", "3 h ago", "2 days ago". */
    public static String ago(Instant time, Instant now) {
        long s = Math.max(0, Duration.between(time, now).getSeconds());
        if (s < 60) {
            return "just now";
        }
        if (s < 3600) {
            return s / 60 + " min ago";
        }
        if (s < 86400) {
            return s / 3600 + " h ago";
        }
        long days = s / 86400;
        return days == 1 ? "1 day ago" : days + " days ago";
    }

    /** "12 Mar 14:05" in this computer's time zone. */
    public static String time(Instant time) {
        return LOCAL.format(time);
    }

    /** "3 days 4 h", "5 h 12 min", "8 min". */
    public static String uptime(long seconds) {
        long d = seconds / 86400;
        long h = seconds % 86400 / 3600;
        long m = seconds % 3600 / 60;
        if (d > 0) {
            return d + (d == 1 ? " day " : " days ") + h + " h";
        }
        return h > 0 ? h + " h " + m + " min" : m + " min";
    }

    /** "production" for prod; other names as they are. */
    public static String envName(String name) {
        return "prod".equals(name) ? "production" : name;
    }

    /** "CPU 12% · RAM 45% of 3.8 GB · Disk 61%", leaving out what is unknown. */
    public static String machine(HealthReport.Machine m) {
        StringBuilder out = new StringBuilder();
        if (m.cpuPercent() >= 0) {
            out.append("CPU ").append(m.cpuPercent()).append('%');
        }
        if (m.memPercent() >= 0) {
            sep(out).append("RAM ").append(m.memPercent()).append("% of ").append(gb(m.memTotalMb()));
        }
        if (m.diskUsedPercent() >= 0) {
            sep(out).append("Disk ").append(m.diskUsedPercent()).append('%');
        }
        return out.isEmpty() ? "No machine figures" : out.toString();
    }

    /** "1.5 GB" for 1536 MB; "512 MB" below 1 GB. */
    public static String gb(long mb) {
        if (mb < 1024) {
            return mb + " MB";
        }
        return String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024.0);
    }

    /** "✓ healthy", "✗ down", "– not set up", "– not checked". */
    public static String health(HealthReport.EnvironmentStatus env) {
        if (env.state() == HealthReport.State.NOT_SET_UP) {
            return "– not set up";
        }
        return switch (env.health()) {
            case HEALTHY -> "✓ healthy";
            case DOWN -> "✗ down";
            case UNKNOWN -> "– not checked";
        };
    }

    /** "deployed 5 min ago", "failed 2 h ago", … */
    public static String deploy(DeployRecord r, Instant now) {
        String word = switch (r.result()) {
            case DEPLOYED -> "deployed";
            case FAILED -> "failed";
            case PAUSED -> "paused";
            case ROLLBACK -> "rolled back";
            case RESTARTED -> "restarted";
        };
        return word + " " + ago(r.time(), now);
    }

    /** Style class for a level: check-ok, check-warn, check-fail. */
    public static String styleOf(HealthReport.Level level) {
        return switch (level) {
            case OK -> "check-ok";
            case WARNING -> "check-warn";
            case PROBLEM -> "check-fail";
        };
    }

    private static StringBuilder sep(StringBuilder out) {
        return out.isEmpty() ? out : out.append(" · ");
    }
}
