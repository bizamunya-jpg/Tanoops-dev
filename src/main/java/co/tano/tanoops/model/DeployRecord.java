package co.tano.tanoops.model;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One line of the deploy log: when, environment, commit, result.
 *
 * <p>{@code deploy.sh} writes {@code <UTC time> <env> RESULT <result> <commit> <message>} to
 * {@code /var/log/tanoops/deploy.log}, and prints the same line without time and env.
 */
public record DeployRecord(Instant time, String environment, String commit, Result result, String message) {

    public enum Result {
        /** The branch's latest commit is live and healthy. */
        DEPLOYED,
        /** The commit failed (build or health); the earlier version was restored if there was one. */
        FAILED,
        /** Tracked files were edited on the server; deploys wait until that is undone. */
        PAUSED,
        /** Someone chose an earlier commit; it is live and the watcher waits for the next push. */
        ROLLBACK,
        /** The same commit started again with new values or settings, and is healthy. */
        RESTARTED
    }

    private static final Pattern LOG_LINE = Pattern.compile(
            "(\\S+) (test|staging|prod) RESULT (deployed|failed|paused|rollback|restarted) ([0-9a-f]{7,40}) ?(.*)");
    private static final Pattern OUTPUT_LINE = Pattern.compile(
            "RESULT (deployed|failed|paused|rollback|restarted) ([0-9a-f]{7,40}) ?(.*)");

    public DeployRecord {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(commit, "commit");
        Objects.requireNonNull(result, "result");
        message = message == null ? "" : message;
    }

    /** The commit's first 7 characters, as git shows it. */
    public String shortCommit() {
        return commit.length() > 7 ? commit.substring(0, 7) : commit;
    }

    /** The commit is live and healthy (a deploy, a chosen rollback or a restart). */
    public boolean success() {
        return result == Result.DEPLOYED || result == Result.ROLLBACK || result == Result.RESTARTED;
    }

    /** A result line from {@code deploy.log}; empty for every other line. */
    public static Optional<DeployRecord> parse(String line) {
        Matcher m = LOG_LINE.matcher(line.strip());
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new DeployRecord(Instant.parse(m.group(1)), m.group(2), m.group(4),
                    result(m.group(3)), m.group(5)));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** The result line {@code deploy.sh} prints while it runs; empty for every other line. */
    public static Optional<DeployRecord> parseOutput(String line, String environment, Instant time) {
        Matcher m = OUTPUT_LINE.matcher(line.strip());
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(new DeployRecord(time, environment, m.group(2), result(m.group(1)), m.group(3)));
    }

    private static Result result(String word) {
        return Result.valueOf(word.toUpperCase(Locale.ROOT));
    }
}
