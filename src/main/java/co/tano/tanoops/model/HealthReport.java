package co.tano.tanoops.model;

import java.util.List;

/**
 * Results of the health check on sign-in.
 */
public record HealthReport(String server, List<HealthReport.Item> items) {

    public enum Level { OK, WARNING, PROBLEM }

    public record Item(String name, Level level, String detail) {
    }
}
