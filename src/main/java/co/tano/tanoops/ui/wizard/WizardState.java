package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.deploy.ServerCheck;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.ssh.SshConnection;
import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the wizard has learned and done so far. Lives only while the wizard is open;
 * {@code .env} values are never written to disk and are cleared when it closes.
 *
 * <p>Fields are used on the JavaFX thread, except {@link #connection}, which background
 * tasks use.
 */
final class WizardState implements AutoCloseable {

    // Server, Check, Prepare
    ServerInfo server;
    private volatile SshConnection connection;
    private volatile boolean byKey;
    ServerCheck.Report report;

    // App, Environments, Values
    AppConfig app;
    /** The repository's .env.example, or what was pasted; null until known. */
    String envExample;
    /** Environment name → variable → value. Never saved. */
    final Map<String, Map<String, String>> values = new LinkedHashMap<>();

    // Deploy, HTTPS, Watcher, Done
    boolean toolsReady;
    boolean keyAddedByHand;
    final Map<String, DeployRecord> deployed = new LinkedHashMap<>();
    final Set<String> httpsDone = new HashSet<>();
    boolean watcherInstalled;
    boolean saved;

    boolean prepared() {
        return server != null && server.prepared();
    }

    List<Environment> environments() {
        return app == null ? List.of() : app.environments();
    }

    /** The connection, replacing (and closing) the previous one. */
    synchronized void connection(SshConnection c, boolean viaKey) {
        SshConnection old = connection;
        connection = c;
        byKey = viaKey;
        if (old != null && old != c) {
            old.close();
        }
    }

    /** The root-password connection from page 1 (Check and Prepare use it). */
    synchronized SshConnection passwordConnection() throws IOException {
        if (connection == null || byKey || !connection.isOpen()) {
            throw new IOException("The connection to the server was lost. Go back to Server and connect again.");
        }
        return connection;
    }

    /** A key login as root, reconnecting if the old one dropped. Background thread. */
    synchronized SshConnection keyConnection(ServerService servers) throws IOException {
        if (connection != null && byKey && connection.isOpen()) {
            return connection;
        }
        connection(servers.connectWithKey(server), true);
        return connection;
    }

    /** Stops whatever runs on the connection (Cancel). */
    void cancelWork() {
        SshConnection c = connection;
        if (c != null) {
            c.cancel();
        }
    }

    @Override
    public synchronized void close() {
        values.values().forEach(Map::clear);
        values.clear();
        if (connection != null) {
            connection.close();
            connection = null;
        }
    }
}
