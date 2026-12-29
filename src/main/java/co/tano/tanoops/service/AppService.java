package co.tano.tanoops.service;

import co.tano.tanoops.deploy.DeployPlan;
import co.tano.tanoops.deploy.EnvFile;
import co.tano.tanoops.deploy.EnvironmentUpdate;
import co.tano.tanoops.deploy.ExistingApp;
import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.deploy.TeamKeys;
import co.tano.tanoops.github.CiWorkflow;
import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.ssh.HostKeyException;
import co.tano.tanoops.ssh.HostKeyStore;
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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.apache.sshd.common.SshException;

/**
 * The list of apps and the operations on a running app: edit environment values, change
 * branch, domains or ports, roll back, deploy again, HTTPS, protect production, add CI,
 * team access; and adding an app a teammate already set up.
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

    /**
     * Removes the app from this computer only; the server and its environments are not touched.
     *
     * @return true if it was there
     */
    public boolean forget(String name) throws IOException {
        return registry.remove(name);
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

    /** The usual name of the team of leads; offered first when protecting production. */
    public static final String LEADS_TEAM = "leads";

    /** The teams of the repository's organisation, for choosing who may release to production. */
    public List<GitHubApi.Team> teams(LocalRegistry.Entry entry) throws IOException, InterruptedException {
        return api().teams(entry.app().repo());
    }

    /**
     * Protects production's branch: every change needs a pull request with one approval,
     * and only members of {@code leadsTeam} may push or merge to it (admins included).
     */
    public void protectProduction(LocalRegistry.Entry entry, String leadsTeam) throws IOException, InterruptedException {
        api().protectBranch(entry.app().repo(), productionBranch(entry), 1, leadsTeam);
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

    // ---- A teammate adds an app that is already set up ---------------------------

    /** The server refused this person's key: someone who can log in must add it first (Team access). */
    public static final class KeyNotAcceptedException extends IOException {
        public KeyNotAcceptedException(String host) {
            super(host + " did not accept your key. Copy your public key from Settings and ask the person who set "
                    + "up the server to add it (app → Team access), then try again.");
        }
    }

    /**
     * Reads an app TanoOps set up on {@code server} (its {@code /etc/tanoops} configuration,
     * no secrets) and remembers it on this computer. Logs in as root with this person's key.
     *
     * <p>A new server's fingerprint must be confirmed first: this throws
     * {@link co.tano.tanoops.ssh.HostKeyException} with status UNKNOWN; trust it and try again.
     *
     * @param hostKeys where the confirmed fingerprint is kept (saved with the app)
     * @throws KeyNotAcceptedException if the server does not accept this person's key
     */
    public LocalRegistry.Entry addExisting(ServerInfo server, HostKeyStore hostKeys) throws IOException {
        AppConfig app;
        try (SshConnection c = connectTo(server)) {
            byte[] appConf = files.read(c, ExistingApp.APP_CONF, ExistingApp.MAX_CONF).orElseThrow(
                    () -> new IOException("No TanoOps app was found on " + server.host() + " ("
                            + ExistingApp.APP_CONF + " is missing). To set up a new server, use New app."));
            Map<String, String> envs = new LinkedHashMap<>();
            for (String name : Environment.NAMES) {
                files.read(c, ExistingApp.envConf(name), ExistingApp.MAX_CONF)
                        .ifPresent(bytes -> envs.put(name, new String(bytes, StandardCharsets.UTF_8)));
            }
            app = ExistingApp.read(new String(appConf, StandardCharsets.UTF_8), envs);
        }
        Optional<LocalRegistry.Entry> known = registry.find(app.name());
        if (known.isPresent() && !sameServer(known.get().server(), server)) {
            throw new IllegalArgumentException("An app called " + app.name() + " is already on this computer, on "
                    + known.get().server().host() + ". TanoOps shows one app per name.");
        }
        String fingerprint = hostKeys.fingerprint(server.host(), server.port()).orElse(server.fingerprint());
        LocalRegistry.Entry entry = new LocalRegistry.Entry(app,
                new ServerInfo(server.host(), server.port(), fingerprint, true),
                known.map(LocalRegistry.Entry::added).orElse(clock.instant().toString()));
        registry.put(entry);
        return entry;
    }

    // ---- Team access -----------------------------------------------------------------

    /** The keys that can log in to the app's server as root (and deploy). */
    public List<TeamKeys.Key> teamKeys(LocalRegistry.Entry entry) throws IOException {
        List<String> lines = new ArrayList<>();
        Step.Script list = TeamKeys.list();
        try (SshConnection c = connect(entry)) {
            require(runner.run(c, ServerService.ADMIN_USER, list, lines::add, STEP_TIMEOUT), list);
        }
        return TeamKeys.parse(lines);
    }

    /**
     * Lets a teammate's key log in to the app's server as root and deploy. That reaches
     * every environment, production included, so the app name must be typed to confirm.
     */
    public void addTeamKey(LocalRegistry.Entry entry, String keyLine, String typedName, Consumer<String> log)
            throws IOException {
        Step.Script add = TeamKeys.add(keyLine);
        if (typedName == null || !typedName.strip().equals(entry.app().name())) {
            throw new IllegalArgumentException("Type " + entry.app().name() + " to confirm: the key can change "
                    + "production too.");
        }
        try (SshConnection c = connect(entry)) {
            int exit = run(c, add, log);
            if (exit == TeamKeys.EXIT_BAD_KEY) {
                throw new IllegalArgumentException("The server refused the key as not a valid ed25519 public key.");
            }
            require(exit, add);
        }
    }

    /**
     * Removes a key from the server. Refuses this person's own key (they would lock
     * themselves out) and the last key root has.
     *
     * @param ownKeyLine this person's public key line
     */
    public void removeTeamKey(LocalRegistry.Entry entry, TeamKeys.Key key, String ownKeyLine, Consumer<String> log)
            throws IOException {
        if (TeamKeys.sameKey(key.line(), ownKeyLine)) {
            throw new IllegalArgumentException("That is your own key: removing it would lock you out of this server.");
        }
        Step.Script remove = TeamKeys.remove(key);
        try (SshConnection c = connect(entry)) {
            int exit = run(c, remove, log);
            if (exit == TeamKeys.EXIT_LAST_KEY) {
                throw new IOException("Refused: it is the only key the server accepts for root.");
            }
            require(exit, remove);
        }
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
        return connectTo(entry.server());
    }

    /** Connects; a refused key becomes {@link KeyNotAcceptedException}. */
    private SshConnection connectTo(ServerInfo server) throws IOException {
        if (connector == null) {
            throw new IllegalStateException("AppService was created without server access");
        }
        try {
            return connector.connect(server);
        } catch (HostKeyException e) {
            throw e;
        } catch (IOException e) {
            if (isAuthFailure(e)) {
                throw new KeyNotAcceptedException(server.host());
            }
            throw e;
        }
    }

    private static boolean isAuthFailure(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String m = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
            if (t instanceof SshException && (m.contains("authentication") || m.contains("auth fail"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameServer(ServerInfo a, ServerInfo b) {
        return a.host().equals(b.host()) && a.port() == b.port();
    }
}
