package co.tano.tanoops.service;

import co.tano.tanoops.deploy.LogCommands;
import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Streams container and deploy logs.
 *
 * <p>Each stream has its own SSH connection, so stopping it (which closes that
 * connection) never disturbs the dashboard's pooled one. Lines arrive masked.
 */
public final class LogService {

    /** A log can be followed for a working day; then it stops by itself. */
    static final Duration FOLLOW_LIMIT = Duration.ofHours(12);
    static final Duration LIST_TIMEOUT = Duration.ofSeconds(30);

    /** Opens a new connection as root with the user's key. */
    @FunctionalInterface
    public interface Connector {
        SshConnection open(ServerInfo server) throws IOException;
    }

    public enum Source {
        /** The environment's containers (one or all). */
        CONTAINERS,
        /** What deploy.sh wrote for the environment. */
        DEPLOY
    }

    /** A log being followed. */
    public static final class Stream {
        private final Thread thread;
        private volatile SshConnection connection;
        private volatile boolean stopped;

        private Stream(Thread thread) {
            this.thread = thread;
        }

        /** Stops following; the end callback then gets no error. */
        public void stop() {
            stopped = true;
            SshConnection c = connection;
            if (c != null) {
                c.close();
            }
            thread.interrupt();
        }

        public boolean running() {
            return thread.isAlive();
        }

        /** Waits for the stream to end (tests). */
        void join(Duration timeout) throws InterruptedException {
            thread.join(timeout);
        }
    }

    private final Connector connector;
    private final StepRunner runner;

    public LogService(Connector connector, StepRunner runner) {
        this.connector = connector;
        this.runner = runner;
    }

    /** The environment's Compose services. Blocks. */
    public List<String> services(LocalRegistry.Entry entry, Environment env) throws IOException {
        List<String> lines = new ArrayList<>();
        Step.Command step = LogCommands.services(entry.app(), env);
        try (SshConnection c = connector.open(entry.server())) {
            int exit = runner.run(c, ServerService.ADMIN_USER, step, lines::add, LIST_TIMEOUT);
            if (exit != 0) {
                throw new IOException("Could not list the " + env.name() + " containers (exit code " + exit
                        + "). Is " + env.name() + " deployed?");
            }
        }
        return LogCommands.parseServices(lines);
    }

    /**
     * Starts following a log in the background. {@code onLine} and {@code onEnd} are
     * called on that background thread.
     *
     * @param service for {@link Source#CONTAINERS}: one service, or null for all
     * @param onEnd called once when the stream ends: null if it was stopped or the log
     *        ended, otherwise the error
     */
    public Stream follow(LocalRegistry.Entry entry, Environment env, Source source, String service,
            Consumer<String> onLine, Consumer<Throwable> onEnd) {
        Step.Command step = source == Source.DEPLOY ? LogCommands.deployLog(env)
                : LogCommands.containers(entry.app(), env, service);
        Stream[] self = new Stream[1];
        Thread thread = Thread.ofVirtual().name("log-" + entry.app().name() + "-" + env.name()).unstarted(() -> {
            Throwable error = null;
            try (SshConnection c = connector.open(entry.server())) {
                self[0].connection = c;
                if (self[0].stopped) {
                    return;
                }
                onLine.accept("── " + step.label() + " (newest " + LogCommands.TAIL + " lines, then live)");
                int exit = runner.run(c, ServerService.ADMIN_USER, step, onLine, FOLLOW_LIMIT);
                if (exit != 0 && !self[0].stopped) {
                    error = new IOException("The log ended with exit code " + exit + ". Is " + env.name()
                            + " deployed?");
                }
            } catch (CancellationException e) {
                // stopped
            } catch (IOException | RuntimeException e) {
                if (!self[0].stopped) {
                    error = e;
                }
            } finally {
                onEnd.accept(error);
            }
        });
        self[0] = new Stream(thread);
        thread.start();
        return self[0];
    }
}
