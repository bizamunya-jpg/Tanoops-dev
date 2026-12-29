package co.tano.tanoops.service;

import co.tano.tanoops.deploy.DeployPlan;
import co.tano.tanoops.deploy.EnvFile;
import co.tano.tanoops.deploy.EnvironmentUpdate;
import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.github.CiWorkflow;
import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.ssh.SftpUploader;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The list of apps and the operations on a running app: edit environment values, change
 * branch, domains or ports, roll back, deploy again, HTTPS, protect production, add CI.
 *
 * <p>Each operation touches one environment only. Values travel over SFTP, never in
 * commands or logs, and are never saved on this computer. Methods block; run them on the
 * {@link BackgroundExecutor}.
 */
public final class AppService {

    public static final String ENV_EXAMPLE = ".env.example";

    /** A {@code .env} larger than this is not a TanoOps one; it is not read. */
    static final int MAX_ENV_FILE = 256 * 1024;
    static final Duration STEP_TIMEOUT = Duration.ofMinutes(5);

    /** The GitHub API with the saved sign-in, if there is one. */
    @FunctionalInterface
    public interface GitHubAccess {
        Optional<GitHubApi> api() throws IOException;
    }

    /** Opens a new connection as root with the user's key. */
    @FunctionalInterface
    public interface Connector {
        SshConnection connect(ServerInfo server) throws IOException;
    }

    /**
     * An environment's values for the edit form.
     *
     * @param names the form's fields: {@code .env.example}'s names, then any others in the file
     * @param values what the server's {@code .env} holds now (TanoOps's own values left out)
     * @param exampleRead false if {@code .env.example} could not be read (not signed in, none)
     */
    public record Values(List<String> names, Map<String, String> values, boolean exampleRead) {

        public Values {
            names = List.copyOf(names);
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        public List<String> missing() {
            return EnvFile.missing(names, values);
        }
    }

    /**
     * After a settings change: the app as saved, the deploy's result, and why HTTPS could
     * not be put back (null if it was, or if there was none).
     */
    public record SettingsResult(LocalRegistry.Entry entry, DeployRecord record, String httpsProblem) {
    }

    private final LocalRegistry registry;
    private final GitHubAccess github;
    private final Connector connector;
    private final StepRunner runner;
    private final SftpUploader files;
    private final DeployService deploys;
    private final Clock clock;

    /** Only the app list and GitHub reads (the wizard); operations need the full constructor. */
    public AppService(LocalRegistry registry, GitHubAccess github) {
        this(registry, github, null, null, null, null, Clock.systemUTC());
    }

    AppService(LocalRegistry registry, GitHubAccess github, Clock clock) {
        this(registry, github, null, null, null, null, clock);
    }

    public AppService(LocalRegistry registry, GitHubAccess github, Connector connector, StepRunner runner,
            SftpUploader files, DeployService deploys) {
        this(registry, github, connector, runner, files, deploys, Clock.systemUTC());
    }

    AppService(LocalRegistry registry, GitHubAccess github, Connector connector, StepRunner runner,
            SftpUploader files, DeployService deploys, Clock clock) {
        this.registry = registry;
        this.github = github;
        this.connector = connector;
        this.runner = runner;
        this.files = files;
        this.deploys = deploys;
        this.clock = clock;
    }

    public List<LocalRegistry.Entry> apps() throws IOException {
        return registry.list();
    }

    /** The app called {@code name} on this computer, if there is one. */
    public Optional<LocalRegistry.Entry> app(String name) throws IOException {
        return registry.find(name);
    }

    /** Remembers a set-up app (configuration and server only, never values). */
    public LocalRegistry.Entry save(AppConfig app, ServerInfo server) throws IOException {
        LocalRegistry.Entry entry = new LocalRegistry.Entry(app, server, clock.instant().toString());
        registry.put(entry);
        return entry;
    }

    /** Whether TanoOps can read from GitHub (signed in). */
    public boolean canReadGitHub() throws IOException {
        return github.api().isPresent();
    }

    /**
     * The repository's {@code .env.example}.
     *
     * @return empty if the repository has none
     * @throws DeployService.NotSignedInException without a GitHub sign-in
     */
    public Optional<String> envExample(String repo) throws IOException, InterruptedException {
        GitHubApi api = github.api().orElseThrow(DeployService.NotSignedInException::new);
        return api.fileText(repo, ENV_EXAMPLE);
    }

    // ---- Edit environment values -------------------------------------------------

    /** Reads the environment's current {@code .env} from the server (over SFTP) for the edit form. */
    public Values values(LocalRegistry.Entry entry, String envName) throws IOException, InterruptedException {
        Environment env = environment(entry, envName);
        Map<String, String> current;
        try (SshConnection c = connect(entry)) {
            current = readEnvFile(c, entry.app(), env);
        }
        String example = null;
        try {
            example = envExample(entry.app().repo()).orElse(null);
        } catch (IOException e) {
            // Not signed in, or GitHub unreachable: the form shows the variables the file has.
        }
        return new Values(EnvFile.formNames(example == null ? "" : example, current), current, example != null);
    }

    /**
     * Writes the environment's new {@code .env} and restarts only that environment.
     *
     * @throws DeployService.DeployFailedException if it is not healthy with the new values;
     *         the values stay as written (put the earlier ones back with this method)
     */
    public DeployRecord saveValues(LocalRegistry.Entry entry, String envName, Map<String, String> values,
            Consumer<String> log) throws IOException {
        Environment env = environment(entry, envName);
        String text = EnvFile.render(entry.app(), env, values);
        List<Step> steps = EnvironmentUpdate.values(entry.app(), env, text);
        try (SshConnection c = connect(entry)) {
            runAllButLast(c, steps, log);
            return deploys.restart(c, env, log);
        }
    }

    // ---- Change branch, domains or ports -----------------------------------------

    /**
     * Changes one environment's branch, domains or ports: rewrites its configuration,
     * {@code .env} (TanoOps's values) and nginx site, puts HTTPS back if it had it, then
     * deploys the new branch or restarts. Other environments are not touched.
     *
     * @param after the environment as it should be (same name)
     */
    public SettingsResult changeSettings(LocalRegistry.Entry entry, Environment after, Consumer<String> log)
            throws IOException {
        Environment before = environment(entry, after.name());
        EnvironmentUpdate.Change change = EnvironmentUpdate.Change.between(before, after);
        if (!change.any()) {
            throw new IllegalArgumentException("Nothing was changed.");
        }
        List<Environment> envs = new ArrayList<>();
        for (Environment e : entry.app().environments()) {
            envs.add(e.name().equals(after.name()) ? after : e);
        }
        AppConfig app = new AppConfig(entry.app().name(), entry.app().repo(), entry.app().healthPath(), envs);

        try (SshConnection c = connect(entry)) {
            Map<String, String> values = readEnvFile(c, entry.app(), before);
            Step.Command certCheck = EnvironmentUpdate.hasCertificate(entry.app(), before);
            boolean hadHttps = runner.run(c, ServerService.ADMIN_USER, certCheck, line -> { }, STEP_TIMEOUT) == 0;

            for (Step step : EnvironmentUpdate.settings(app, before, after, EnvFile.render(app, after, values))) {
                int exit = run(c, step, log);
                if (exit != 0 && step instanceof Step.Script s && s.name().equals("ports-free.sh")) {
                    throw new IOException("Port " + after.ports().frontend() + " or " + after.ports().backend()
                            + " is already used on the server (see the log). Nothing was changed.");
                }
                require(exit, step);
            }
            LocalRegistry.Entry saved = new LocalRegistry.Entry(app, entry.server(), entry.added());
            registry.put(saved);

            String httpsProblem = null;
            if (hadHttps) {
                try {
                    deploys.enableHttps(c, app, after, null, log);
                } catch (IOException e) {
                    httpsProblem = e.getMessage();
                }
            }
            DeployRecord record = change.branch() ? deploys.redeploy(c, after, log) : deploys.restart(c, after, log);
            return new SettingsResult(saved, record, httpsProblem);
        }
    }

    // ---- Rollback, deploy again, HTTPS --------------------------------------------

    /** Commits the environment can return to, newest first. */
    public List<DeployRecord> rollbackChoices(LocalRegistry.Entry entry, String envName) throws IOException {
        Environment env = environment(entry, envName);
        try (SshConnection c = connect(entry)) {
            return deploys.rollbackChoices(c, env);
        }
    }

    /**
     * Returns the environment to {@code commit}; the watcher leaves it there until the next push.
     *
     * @param typedName for production, the app name the person typed to confirm
     */
    public DeployRecord rollback(LocalRegistry.Entry entry, String envName, String commit, String typedName,
            Consumer<String> log) throws IOException {
        Environment env = environment(entry, envName);
        try (SshConnection c = connect(entry)) {
            return deploys.rollback(c, entry.app(), env, commit, typedName, log);
        }
    }

    /** Deploys the branch's latest commit again, even one that failed before. */
    public DeployRecord redeploy(LocalRegistry.Entry entry, String envName, Consumer<String> log) throws IOException {
        Environment env = environment(entry, envName);
        try (SshConnection c = connect(entry)) {
            return deploys.redeploy(c, env, log);
        }
    }

    /** certbot certificates for the environment's domains (their DNS must point at the server). */
    public void enableHttps(LocalRegistry.Entry entry, String envName, String email, Consumer<String> log)
            throws IOException {
        Environment env = environment(entry, envName);
        try (SshConnection c = connect(entry)) {
            deploys.enableHttps(c, entry.app(), env, email, log);
        }
    }

    // ---- GitHub: protect production, add CI ---------------------------------------

    /** The production branch's protection on GitHub; empty if it has none. */
    public Optional<GitHubApi.Protection> productionProtection(LocalRegistry.Entry entry)
            throws IOException, InterruptedException {
        return api().branchProtection(entry.app().repo(), productionBranch(entry));
    }

    /** Requires a reviewed pull request (one approval) for every change to production's branch. */
    public void protectProduction(LocalRegistry.Entry entry) throws IOException, InterruptedException {
        api().protectBranch(entry.app().repo(), productionBranch(entry), 1);
    }

    /**
     * Opens a pull request that adds a build check (GitHub Actions); the team decides
     * whether to merge it.
     *
     * @return the pull request's web address
     */
    public String addCi(LocalRegistry.Entry entry) throws IOException, InterruptedException {
        AppConfig app = entry.app();
        return api().openPullRequestAddingFile(app.repo(), CiWorkflow.baseBranch(app), CiWorkflow.BRANCH,
                CiWorkflow.PATH, CiWorkflow.yaml(app), CiWorkflow.TITLE, CiWorkflow.description(app));
    }

    // ---- Helpers -------------------------------------------------------------------

    private static String productionBranch(LocalRegistry.Entry entry) {
        return entry.app().environment("prod").map(Environment::branch)
                .orElseThrow(() -> new IllegalArgumentException(entry.app().name() + " has no production."));
    }

    private GitHubApi api() throws IOException {
        return github.api().orElseThrow(DeployService.NotSignedInException::new);
    }

    private static Environment environment(LocalRegistry.Entry entry, String envName) {
        return entry.app().environment(envName).orElseThrow(
                () -> new IllegalArgumentException(entry.app().name() + " has no environment " + envName));
    }

    private Map<String, String> readEnvFile(SshConnection c, AppConfig app, Environment env) throws IOException {
        byte[] bytes = files.read(c, DeployPlan.envFilePath(app, env), MAX_ENV_FILE).orElseThrow(
                () -> new IOException(env.name() + " has no .env on the server. Set it up with the wizard first."));
        Map<String, String> values = new LinkedHashMap<>(EnvFile.parse(new String(bytes, StandardCharsets.UTF_8)));
        values.keySet().removeAll(EnvFile.RESERVED);
        return values;
    }

    private void runAllButLast(SshConnection c, List<Step> steps, Consumer<String> log)
            throws IOException {
        for (Step step : steps.subList(0, steps.size() - 1)) {
            require(run(c, step, log), step);
        }
    }

    private int run(SshConnection c, Step step, Consumer<String> log) throws IOException {
        log.accept("── " + step.label());
        return runner.run(c, ServerService.ADMIN_USER, step, log, STEP_TIMEOUT);
    }

    private static void require(int exit, Step step) throws IOException {
        if (exit != 0) {
            throw new IOException(step.label() + " failed (exit code " + exit + "). See the log; "
                    + "it is safe to try again.");
        }
    }

    private SshConnection connect(LocalRegistry.Entry entry) throws IOException {
        if (connector == null) {
            throw new IllegalStateException("AppService was created without server access");
        }
        return connector.connect(entry.server());
    }
}
