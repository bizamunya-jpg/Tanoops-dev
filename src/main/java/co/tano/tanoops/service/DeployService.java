package co.tano.tanoops.service;

import co.tano.tanoops.deploy.DeployPlan;
import co.tano.tanoops.deploy.EnvFile;
import co.tano.tanoops.deploy.NginxConfig;
import co.tano.tanoops.deploy.Rollback;
import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.deploy.WatcherInstall;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.StepRunner;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * First deploy of each environment; install the watcher.
 *
 * <p>Wizard order: {@link #prepareServer} once, {@link #deploy} for each environment,
 * {@link #enableHttps} for each, {@link #installWatcher}. Methods block; run them on the
 * {@link BackgroundExecutor}. Server output goes to {@code log} (already masked);
 * {@code .env} values never do.
 */
public final class DeployService {

    static final Duration STEP_TIMEOUT = Duration.ofMinutes(5);
    static final Duration DEPLOY_TIMEOUT = Duration.ofMinutes(30);

    /** Registers the server's read-only key on the repository (GitHub API). */
    @FunctionalInterface
    public interface DeployKeys {
        /**
         * @return true if the key was added, false if the repository already had it
         * @throws NotSignedInException if there is no GitHub sign-in to do it with
         */
        boolean register(String repo, String title, String publicKeyLine) throws IOException, InterruptedException;
    }

    /** No GitHub sign-in is available. */
    public static final class NotSignedInException extends IOException {
        public NotSignedInException() {
            super("Not signed in to GitHub");
        }
    }

    /**
     * TanoOps could not add the server's key to GitHub itself: the person adds it on the
     * repository's Deploy keys page (read-only), then calls {@link #prepareServer} again
     * with {@code keyAddedByHand}.
     */
    public static final class DeployKeyNeededException extends IOException {
        private final String publicKeyLine;
        private final String settingsUrl;

        DeployKeyNeededException(String repo, String publicKeyLine) {
            super("Add the server's key to " + repo + " on GitHub as a read-only deploy key, then continue.");
            this.publicKeyLine = publicKeyLine;
            this.settingsUrl = "https://github.com/" + repo + "/settings/keys/new";
        }

        public String publicKeyLine() {
            return publicKeyLine;
        }

        public String settingsUrl() {
            return settingsUrl;
        }
    }

    /** {@code deploy.sh} did not leave a healthy new version. */
    public static final class DeployFailedException extends IOException {
        private final transient DeployRecord record;
        private final int exitCode;

        DeployFailedException(String message, int exitCode, DeployRecord record) {
            super(message);
            this.exitCode = exitCode;
            this.record = record;
        }

        /** The result line, if deploy.sh got that far. */
        public Optional<DeployRecord> record() {
            return Optional.ofNullable(record);
        }

        public int exitCode() {
            return exitCode;
        }
    }

    private final StepRunner runner;
    private final DeployKeys deployKeys;
    private final Clock clock;

    public DeployService(StepRunner runner, DeployKeys deployKeys) {
        this(runner, deployKeys, Clock.systemUTC());
    }

    DeployService(StepRunner runner, DeployKeys deployKeys, Clock clock) {
        this.runner = runner;
        this.deployKeys = deployKeys;
        this.clock = clock;
    }

    /**
     * Installs deploy.sh, the watcher script and the app configuration, creates the
     * server's read-only GitHub key and adds it to the repository.
     *
     * @param serverName shown in the key's title on GitHub
     * @param keyAddedByHand the person added the key on GitHub after a {@link DeployKeyNeededException}
     * @return the server's public key line
     */
    public String prepareServer(SshConnection connection, AppConfig app, String serverName, boolean keyAddedByHand,
            Consumer<String> log) throws IOException, InterruptedException {
        for (Step step : DeployPlan.installTools(app)) {
            require(run(connection, step, log, STEP_TIMEOUT), step);
        }
        List<String> lines = new ArrayList<>();
        Step.Script keyStep = DeployPlan.deployKey();
        require(run(connection, keyStep, tee(lines, log), STEP_TIMEOUT), keyStep);
        String key = DeployPlan.parseDeployKey(lines)
                .orElseThrow(() -> new IOException("The server did not print its deploy key. See the log."));
        if (keyAddedByHand) {
            return key;
        }
        log.accept("── Add the server's read-only key to " + app.repo() + " on GitHub");
        try {
            boolean added = deployKeys.register(app.repo(), "TanoOps " + serverName, key);
            log.accept(added ? "Key added" : "The repository already has this key");
        } catch (NotSignedInException e) {
            throw new DeployKeyNeededException(app.repo(), key);
        }
        return key;
    }

    /**
     * First deploy of one environment: configuration, port check, clone, {@code .env},
     * nginx site, then build, start and health-check.
     *
     * @param values the person's {@code .env} values (TanoOps adds its own)
     * @return the result line of the deploy
     * @throws DeployFailedException if the new version is not live and healthy
     */
    public DeployRecord deploy(SshConnection connection, AppConfig app, Environment env, Map<String, String> values,
            Consumer<String> log) throws IOException {
        List<Step> steps = DeployPlan.firstDeploy(app, env, EnvFile.render(app, env, values));
        Step last = steps.getLast();
        for (Step step : steps.subList(0, steps.size() - 1)) {
            int exit = run(connection, step, log, STEP_TIMEOUT);
            if (exit != 0 && step instanceof Step.Script s && s.name().equals("ports-free.sh")) {
                throw new IOException("Port " + env.ports().frontend() + " or " + env.ports().backend()
                        + " is already used on the server (see the log). Choose other ports for " + env.name() + ".");
            }
            require(exit, step);
        }
        return runDeploy(connection, (Step.Command) last, env, log);
    }

    /** Deploys the branch's latest commit again (even one that failed before). */
    public DeployRecord redeploy(SshConnection connection, Environment env, Consumer<String> log) throws IOException {
        return runDeploy(connection, DeployPlan.deploy(env, true), env, log);
    }

    /** Builds and starts the current commit again (after new values or settings) and health-checks it. */
    public DeployRecord restart(SshConnection connection, Environment env, Consumer<String> log) throws IOException {
        return runDeploy(connection, DeployPlan.restart(env), env, log);
    }

    /**
     * Returns the environment to an earlier commit of its branch.
     *
     * @param typedName for production, the app name the person typed to confirm
     */
    public DeployRecord rollback(SshConnection connection, AppConfig app, Environment env, String commit,
            String typedName, Consumer<String> log) throws IOException {
        if (!Rollback.confirmed(app, env, typedName)) {
            throw new IllegalArgumentException("Type the app name (" + app.name() + ") to roll back production.");
        }
        return runDeploy(connection, Rollback.to(env, commit), env, log);
    }

    /** Commits the environment can return to, newest first. */
    public List<DeployRecord> rollbackChoices(SshConnection connection, Environment env) throws IOException {
        List<String> lines = new ArrayList<>();
        int exit = runner.run(connection, ServerService.ADMIN_USER, Rollback.history(), lines::add, STEP_TIMEOUT);
        require(exit, Rollback.history());
        return Rollback.choices(lines, env);
    }

    /**
     * certbot certificates for the environment's two domains. Their DNS must already
     * point at the server.
     *
     * @param email for Let's Encrypt expiry notices; null for none
     */
    public void enableHttps(SshConnection connection, AppConfig app, Environment env, String email,
            Consumer<String> log) throws IOException {
        Step.Command step = NginxConfig.https(app, env, email);
        int exit = run(connection, step, log, STEP_TIMEOUT);
        if (exit != 0) {
            throw new IOException("certbot could not get certificates for " + env.frontendDomain() + " and "
                    + env.backendDomain() + " (exit code " + exit + "). Check that both domains point at "
                    + "this server, then try again. See the log.");
        }
    }

    /** Installs and starts the watcher; from now on pushes deploy by themselves. */
    public void installWatcher(SshConnection connection, Consumer<String> log) throws IOException {
        for (Step step : WatcherInstall.steps()) {
            require(run(connection, step, log, STEP_TIMEOUT), step);
        }
    }

    private DeployRecord runDeploy(SshConnection connection, Step.Command step, Environment env, Consumer<String> log)
            throws IOException {
        AtomicReference<DeployRecord> record = new AtomicReference<>();
        int exit = run(connection, step, line -> {
            DeployRecord.parseOutput(line, env.name(), clock.instant()).ifPresent(record::set);
            log.accept(line);
        }, DEPLOY_TIMEOUT);
        DeployRecord result = record.get();
        String detail = result == null ? "" : ": " + result.message();
        return switch (exit) {
            case 0 -> {
                if (result == null) {
                    throw new IOException("deploy.sh finished without a result line. See the log.");
                }
                yield result;
            }
            case DeployPlan.EXIT_PAUSED -> throw new DeployFailedException("Deploys of " + env.name()
                    + " are paused: files tracked by git were edited on the server. Undo those edits "
                    + "(git checkout -- . in the environment's folder) and try again.", exit, result);
            case DeployPlan.EXIT_SKIPPED -> throw new DeployFailedException("This commit failed before and was "
                    + "not tried again. Push a fix, or deploy again.", exit, result);
            case DeployPlan.EXIT_CONFIG -> throw new DeployFailedException("The environment is not set up on the "
                    + "server (exit code 2). See the log.", exit, result);
            default -> throw new DeployFailedException("The deploy of " + env.name() + " failed" + detail
                    + ". See the log.", exit, result);
        };
    }

    private int run(SshConnection connection, Step step, Consumer<String> log, Duration timeout) throws IOException {
        log.accept("── " + step.label());
        return runner.run(connection, ServerService.ADMIN_USER, step, log, timeout);
    }

    private static void require(int exit, Step step) throws IOException {
        if (exit != 0) {
            throw new IOException(step.label() + " failed (exit code " + exit + "). See the log; "
                    + "it is safe to try again.");
        }
    }

    private static Consumer<String> tee(List<String> lines, Consumer<String> log) {
        return line -> {
            lines.add(line);
            log.accept(line);
        };
    }
}
