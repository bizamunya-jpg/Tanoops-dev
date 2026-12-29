package co.tano.tanoops.service;

import co.tano.tanoops.deploy.Rollback;
import co.tano.tanoops.deploy.StatusCheck;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.ssh.CommandTimeoutException;
import co.tano.tanoops.ssh.HostKeyException;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.SshPool;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Health check on sign-in; per-environment status for the dashboard and app detail.
 *
 * <p>One {@code status.sh} run per server, over the pooled connection, all servers at
 * once. The newest result for each app is kept so screens can show it straight away.
 * Methods block; run them on the {@link BackgroundExecutor}.
 */
public final class HealthService {

    static final Duration STATUS_TIMEOUT = Duration.ofSeconds(30);
    static final Duration HISTORY_TIMEOUT = Duration.ofSeconds(30);

    /** How many deploys the app detail shows per environment. */
    public static final int RECENT_DEPLOYS = 10;

    /** Pooled connections to servers, as root with the user's key. */
    public interface Connections {
        SshConnection get(ServerInfo server) throws IOException;

        /** Forgets a connection that failed, so the next {@link #get} connects again. */
        void evict(ServerInfo server);

        static Connections of(SshPool pool) {
            return new Connections() {
                @Override
                public SshConnection get(ServerInfo s) throws IOException {
                    return pool.get(s.host(), s.port(), ServerService.ADMIN_USER);
                }

                @Override
                public void evict(ServerInfo s) {
                    pool.evict(s.host(), s.port(), ServerService.ADMIN_USER);
                }
            };
        }
    }

    /**
     * The result of checking one app's server: a report, or why the server could not be
     * reached (then {@code report} is null).
     */
    public record Checked(LocalRegistry.Entry entry, HealthReport report, Throwable error) {

        public Checked {
            Objects.requireNonNull(entry, "entry");
            if ((report == null) == (error == null)) {
                throw new IllegalArgumentException("Either a report or an error");
            }
        }

        public boolean online() {
            return report != null;
        }

        /** PROBLEM when the server cannot be reached; otherwise the worst item. */
        public HealthReport.Level level() {
            return online() ? report.worst() : HealthReport.Level.PROBLEM;
        }
    }

    private final Connections connections;
    private final StepRunner runner;
    private final Clock clock;
    private final Map<String, Checked> latest = new ConcurrentHashMap<>();

    public HealthService(Connections connections, StepRunner runner) {
        this(connections, runner, Clock.systemUTC());
    }

    HealthService(Connections connections, StepRunner runner, Clock clock) {
        this.connections = connections;
        this.runner = runner;
        this.clock = clock;
    }

    /** Checks one app's server. Never throws for an unreachable server: see {@link Checked#error()}. */
    public Checked check(LocalRegistry.Entry entry) {
        Checked result;
        try {
            result = new Checked(entry, status(entry.server()), null);
        } catch (IOException | RuntimeException e) {
            if (e instanceof CancellationException c) {
                throw c;
            }
            result = new Checked(entry, null, e);
        }
        latest.put(entry.app().name(), result);
        return result;
    }

    /** Checks every app's server at the same time; results in the same order. */
    public List<Checked> checkAll(List<LocalRegistry.Entry> entries) throws InterruptedException {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Checked>> futures = new ArrayList<>();
            for (LocalRegistry.Entry entry : entries) {
                futures.add(pool.submit(() -> check(entry)));
            }
            List<Checked> results = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) {
                try {
                    results.add(futures.get(i).get());
                } catch (ExecutionException e) {
                    results.add(new Checked(entries.get(i), null, e.getCause()));
                }
            }
            return results;
        }
    }

    /** The newest result for the app, if it was checked since TanoOps started. */
    public Optional<Checked> latest(String appName) {
        return Optional.ofNullable(latest.get(appName));
    }

    /** Each environment's recent deploys, newest first (one read of the deploy log). */
    public Map<String, List<DeployRecord>> recentDeploys(LocalRegistry.Entry entry) throws IOException {
        List<String> lines = new ArrayList<>();
        int exit = withRetry(entry.server(),
                c -> runner.run(c, ServerService.ADMIN_USER, Rollback.history(), lines::add, HISTORY_TIMEOUT),
                lines::clear);
        if (exit != 0) {
            throw new IOException("Could not read the deploy history (exit code " + exit + ").");
        }
        Map<String, List<DeployRecord>> byEnv = new LinkedHashMap<>();
        for (Environment env : entry.app().environments()) {
            byEnv.put(env.name(), lines.stream()
                    .flatMap(l -> DeployRecord.parse(l).stream())
                    .filter(r -> r.environment().equals(env.name()))
                    .sorted(Comparator.comparing(DeployRecord::time).reversed())
                    .limit(RECENT_DEPLOYS)
                    .toList());
        }
        return byEnv;
    }

    private HealthReport status(ServerInfo server) throws IOException {
        List<String> lines = new ArrayList<>();
        int exit = withRetry(server,
                c -> runner.run(c, ServerService.ADMIN_USER, StatusCheck.step(), lines::add, STATUS_TIMEOUT),
                lines::clear);
        if (exit != 0) {
            throw new IOException("The status check did not finish on " + server.host() + " (exit code " + exit
                    + ").");
        }
        return StatusCheck.parse(server.host(), clock.instant(), lines);
    }

    @FunctionalInterface
    private interface Work {
        int run(SshConnection connection) throws IOException;
    }

    /** A pooled connection may have gone stale (server restarted): connect once more. */
    private int withRetry(ServerInfo server, Work work, Runnable reset) throws IOException {
        try {
            return work.run(connections.get(server));
        } catch (IOException first) {
            connections.evict(server);
            if (first instanceof HostKeyException || first instanceof CommandTimeoutException) {
                throw first;
            }
            reset.run();
            try {
                return work.run(connections.get(server));
            } catch (IOException second) {
                connections.evict(server);
                throw second;
            }
        }
    }
}
