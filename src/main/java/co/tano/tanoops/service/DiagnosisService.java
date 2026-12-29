package co.tano.tanoops.service;

import co.tano.tanoops.deploy.Diagnosis;
import co.tano.tanoops.deploy.Diagnosis.Area;
import co.tano.tanoops.deploy.Diagnosis.Finding;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport.Level;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.ssh.CommandTimeoutException;
import co.tano.tanoops.ssh.HostKeyException;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ssh.StepRunner;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Works out why a server or app is down: DNS, network, SSH login, host key, then the
 * containers, nginx and previous-boot logs on the server.
 *
 * <p>Checks run from the outside in and stop at the first one that makes the rest
 * impossible (no route to the server, login refused). Blocks; run it on the
 * {@link BackgroundExecutor}.
 */
public final class DiagnosisService {

    static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);
    static final Duration SERVER_TIMEOUT = Duration.ofMinutes(2);

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    /** Looks up a name in DNS. */
    @FunctionalInterface
    public interface Resolver {
        List<InetAddress> resolve(String name) throws UnknownHostException;

        Resolver SYSTEM = name -> Arrays.asList(InetAddress.getAllByName(name));
    }

    /** Whether a TCP port answers. */
    @FunctionalInterface
    public interface Probe {
        boolean open(String host, int port, Duration timeout);

        Probe SYSTEM = (host, port, timeout) -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), (int) timeout.toMillis());
                return true;
            } catch (IOException e) {
                return false;
            }
        };
    }

    /** Opens a new connection as root with the user's key (not the pooled one: this tests the login). */
    @FunctionalInterface
    public interface Connector {
        SshConnection connect(ServerInfo server) throws IOException;
    }

    private final Resolver resolver;
    private final Probe probe;
    private final Connector connector;
    private final StepRunner runner;

    public DiagnosisService(Resolver resolver, Probe probe, Connector connector, StepRunner runner) {
        this.resolver = resolver;
        this.probe = probe;
        this.connector = connector;
        this.runner = runner;
    }

    /**
     * Diagnoses one environment, or all of the app's when {@code envName} is null.
     *
     * @param onFinding gets each finding as soon as it is known (background thread)
     */
    public Diagnosis.Report diagnose(LocalRegistry.Entry entry, String envName, Consumer<Finding> onFinding) {
        List<Finding> findings = new ArrayList<>();
        Consumer<Finding> add = f -> {
            findings.add(f);
            onFinding.accept(f);
        };
        List<Environment> envs = envName == null ? entry.app().environments()
                : entry.app().environment(envName).map(List::of).orElseThrow(
                        () -> new IllegalArgumentException(entry.app().name() + " has no environment " + envName));
        ServerInfo server = entry.server();

        Set<String> serverIps = serverAddresses(server, add);
        if (serverIps.isEmpty()) {
            return new Diagnosis.Report(findings);
        }
        for (Environment env : envs) {
            domain(env.frontendDomain(), serverIps, add);
            domain(env.backendDomain(), serverIps, add);
        }
        if (!network(server, add)) {
            return new Diagnosis.Report(findings);
        }
        try (SshConnection connection = login(server, add)) {
            if (connection != null) {
                onServer(connection, envName == null ? null : envs.getFirst(), add);
            }
        }
        return new Diagnosis.Report(findings);
    }

    /** The server's IP addresses; empty (and a finding) if its name does not resolve. */
    private Set<String> serverAddresses(ServerInfo server, Consumer<Finding> add) {
        if (IPV4.matcher(server.host()).matches()) {
            return Set.of(server.host());
        }
        try {
            Set<String> ips = addresses(server.host());
            add.accept(Finding.of(Area.DNS, Level.OK, "server-dns", "The server name " + server.host()
                    + " points at " + String.join(", ", ips), ""));
            return ips;
        } catch (UnknownHostException e) {
            add.accept(Finding.of(Area.DNS, Level.PROBLEM, "server-dns", "The server name " + server.host()
                    + " cannot be found in DNS", "Check the name, or use the VPS's IP address from GoDaddy instead. "
                    + "If other websites do not open either, check this computer's internet connection."));
            return Set.of();
        }
    }

    private void domain(String domain, Set<String> serverIps, Consumer<Finding> add) {
        String id = "dns:" + domain;
        String ip = String.join(" or ", serverIps);
        try {
            Set<String> ips = addresses(domain);
            if (ips.stream().anyMatch(serverIps::contains)) {
                add.accept(Finding.of(Area.DNS, Level.OK, id, domain + " points at the server", ""));
            } else {
                add.accept(Finding.of(Area.DNS, Level.PROBLEM, id, domain + " points at " + String.join(", ", ips)
                        + ", not at the server (" + ip + ")", "In GoDaddy DNS, change the A record of " + domain
                        + " to " + ip + ". Changes can take up to an hour to reach everyone. If you put a proxy "
                        + "such as Cloudflare in front on purpose, this is expected."));
            }
        } catch (UnknownHostException e) {
            add.accept(Finding.of(Area.DNS, Level.PROBLEM, id, domain + " has no DNS record", "In GoDaddy DNS, add "
                    + "an A record for " + domain + " pointing at " + ip + ". New records can take up to an hour "
                    + "to work."));
        }
    }

    /** False if the server's SSH port does not answer: nothing further can be checked. */
    private boolean network(ServerInfo server, Consumer<Finding> add) {
        if (!probe.open(server.host(), server.port(), PROBE_TIMEOUT)) {
            add.accept(Finding.of(Area.NETWORK, Level.PROBLEM, "ssh-port", "The server does not answer on port "
                    + server.port() + " (SSH)", "Check in the GoDaddy control panel that the VPS is running, and "
                    + "restart it there if it is not. If it is running, check this computer's internet "
                    + "connection."));
            return false;
        }
        add.accept(Finding.of(Area.NETWORK, Level.OK, "ssh-port", "The server answers on port " + server.port(), ""));
        if (probe.open(server.host(), 80, PROBE_TIMEOUT)) {
            add.accept(Finding.of(Area.NETWORK, Level.OK, "http-port", "The server answers on port 80 (web)", ""));
        } else {
            add.accept(Finding.of(Area.NETWORK, Level.PROBLEM, "http-port", "The server does not answer on port 80, "
                    + "so no website on it can be reached", "nginx is probably stopped, or the firewall blocks "
                    + "port 80. The server checks below say which."));
        }
        if (probe.open(server.host(), 443, PROBE_TIMEOUT)) {
            add.accept(Finding.of(Area.NETWORK, Level.OK, "https-port", "The server answers on port 443 (HTTPS)",
                    ""));
        } else {
            add.accept(Finding.of(Area.NETWORK, Level.WARNING, "https-port", "The server does not answer on port "
                    + "443 (HTTPS)", "Expected until HTTPS is set up. Afterwards it means nginx is stopped or "
                    + "the firewall blocks 443."));
        }
        return true;
    }

    /** A connection, or null (and a finding) if the login failed. */
    private SshConnection login(ServerInfo server, Consumer<Finding> add) {
        try {
            SshConnection connection = connector.connect(server);
            add.accept(Finding.of(Area.SSH, Level.OK, "login", "Logged in with your key", ""));
            add.accept(Finding.of(Area.HOST_KEY, Level.OK, "host-key", "The server's identity matches the "
                    + "fingerprint you confirmed", ""));
            return connection;
        } catch (HostKeyException e) {
            if (e.status() == HostKeyStore.Status.CHANGED) {
                add.accept(Finding.of(Area.HOST_KEY, Level.PROBLEM, "host-key", "The server's identity changed: "
                        + "it shows " + e.presentedFingerprint() + " instead of " + e.expectedFingerprint(),
                        "If the VPS was reinstalled, remove it from the known servers in Settings and connect again. "
                        + "If not, someone may be between you and the server: do not continue, and tell your "
                        + "lead."));
            } else {
                add.accept(Finding.of(Area.HOST_KEY, Level.PROBLEM, "host-key", "This computer has not confirmed "
                        + "the server's fingerprint yet", "Add the app again on this computer to confirm the "
                        + "server's fingerprint."));
            }
        } catch (CommandTimeoutException e) {
            add.accept(Finding.of(Area.SSH, Level.PROBLEM, "login", "The server accepts connections but does not "
                    + "finish the login", "The server may be overloaded or out of memory. Restart the VPS in the "
                    + "GoDaddy control panel if it stays like this."));
        } catch (IOException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (m.contains("auth")) {
                add.accept(Finding.of(Area.SSH, Level.PROBLEM, "login", "The server refused your key",
                        "Your key is not on this server. Ask whoever set the app up to add your public key "
                                + "(Settings shows it) to the server."));
            } else {
                add.accept(Finding.of(Area.SSH, Level.PROBLEM, "login", "Could not log in: " + e.getMessage(),
                        "Try again in a minute. If it keeps failing, restart the VPS in the GoDaddy control panel."));
            }
        }
        return null;
    }

    private void onServer(SshConnection connection, Environment env, Consumer<Finding> add) {
        List<String> lines = new ArrayList<>();
        Diagnosis.Finding failure = null;
        try {
            int exit = runner.run(connection, ServerService.ADMIN_USER, Diagnosis.step(env), lines::add,
                    SERVER_TIMEOUT);
            if (exit != 0) {
                failure = Finding.of(Area.SERVER, Level.PROBLEM, "diagnose", "The checks on the server stopped "
                        + "early (exit code " + exit + ")", "Try again. If it keeps failing, the lines below say "
                        + "why.");
            }
        } catch (IOException e) {
            failure = Finding.of(Area.SERVER, Level.PROBLEM, "diagnose", "The checks on the server did not finish: "
                    + e.getMessage(), "The server may be overloaded. Try again in a minute.");
        }
        Diagnosis.parse(lines).forEach(add);
        if (failure != null) {
            add.accept(new Finding(failure.area(), failure.level(), failure.id(), failure.message(), failure.fix(),
                    lines.subList(Math.max(0, lines.size() - 10), lines.size())));
        }
    }

    private Set<String> addresses(String name) throws UnknownHostException {
        Set<String> ips = new LinkedHashSet<>();
        for (InetAddress a : resolver.resolve(name)) {
            ips.add(a.getHostAddress());
        }
        if (ips.isEmpty()) {
            throw new UnknownHostException(name);
        }
        return ips;
    }
}
