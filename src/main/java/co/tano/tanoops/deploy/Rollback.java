package co.tano.tanoops.deploy;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Steps to return an environment to a chosen commit.
 *
 * <p>{@code deploy.sh --to <commit>} builds and health-checks that commit (only one on the
 * environment's branch), and the watcher leaves the environment there until the next push.
 */
public final class Rollback {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{7,40}");

    /** How many result lines to read back from the deploy log. */
    static final int HISTORY_LINES = 500;

    private Rollback() {
    }

    /** Production asks the person to type the app name before rolling back. */
    public static boolean needsTypedConfirmation(Environment env) {
        return "prod".equals(env.name());
    }

    /** The typed confirmation matches. */
    public static boolean confirmed(AppConfig app, Environment env, String typed) {
        return !needsTypedConfirmation(env) || (typed != null && typed.strip().equals(app.name()));
    }

    public static Step.Command to(Environment env, String commit) {
        if (commit == null || !COMMIT.matcher(commit).matches()) {
            throw new IllegalArgumentException("Not a commit id: " + commit);
        }
        return DeployPlan.deployCommand("Return " + env.name() + " to " + commit.substring(0, 7), env.name(),
                " --to " + commit);
    }

    /** Reads the result lines of the deploy log (all environments). */
    public static Step.Command history() {
        return new Step.Command("Read the deploy history",
                "grep -h ' RESULT ' " + DeployPlan.DEPLOY_LOG + " 2>/dev/null | tail -n " + HISTORY_LINES
                        + " || true", false);
    }

    /**
     * Commits of {@code env} that were live and healthy, newest first, each once, without
     * the one running now: the choices for a rollback.
     */
    public static List<DeployRecord> choices(List<String> historyLines, Environment env) {
        List<DeployRecord> records = new ArrayList<>();
        for (String line : historyLines) {
            DeployRecord.parse(line).filter(r -> r.environment().equals(env.name())).ifPresent(records::add);
        }
        records.sort(Comparator.comparing(DeployRecord::time).reversed());
        String current = records.stream().filter(DeployRecord::success).findFirst().map(DeployRecord::commit)
                .orElse(null);
        Set<String> seen = new LinkedHashSet<>();
        List<DeployRecord> choices = new ArrayList<>();
        for (DeployRecord r : records) {
            if (r.success() && !r.commit().equals(current) && seen.add(r.commit())) {
                choices.add(r);
            }
        }
        return choices;
    }
}
