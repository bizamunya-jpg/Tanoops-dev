package co.tano.tanoops.ssh;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps one connection per server for the dashboard.
 *
 * <p>{@link #get} reuses an open connection or opens a new one. Different servers connect
 * in parallel; callers asking for the same server at once share one connection.
 */
public final class SshPool implements AutoCloseable {

    /** Opens a new connection, e.g. with the user's personal key. */
    @FunctionalInterface
    public interface Connector {
        SshConnection connect(String host, int port, String user) throws IOException;
    }

    /** A lock (not {@code synchronized}, which pins virtual threads on Java 21) and its connection. */
    private static final class Slot {
        final ReentrantLock lock = new ReentrantLock();
        SshConnection connection;
    }

    private final Connector connector;
    private final Map<String, Slot> slots = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public SshPool(Connector connector) {
        this.connector = connector;
    }

    /** An open connection to {@code user@host:port}; connects if needed. */
    public SshConnection get(String host, int port, String user) throws IOException {
        if (closed) {
            throw new IllegalStateException("SSH pool is closed");
        }
        Slot slot = slots.computeIfAbsent(key(host, port, user), k -> new Slot());
        slot.lock.lock();
        try {
            if (slot.connection == null || !slot.connection.isOpen()) {
                if (slot.connection != null) {
                    slot.connection.close();
                    slot.connection = null;
                }
                slot.connection = connector.connect(host, port, user);
            }
            return slot.connection;
        } finally {
            slot.lock.unlock();
        }
    }

    /** Closes and forgets the connection, e.g. after a failure or when a server is removed. */
    public void evict(String host, int port, String user) {
        Slot slot = slots.remove(key(host, port, user));
        if (slot != null) {
            slot.lock.lock();
            try {
                if (slot.connection != null) {
                    slot.connection.close();
                }
            } finally {
                slot.lock.unlock();
            }
        }
    }

    /** Number of servers with an open connection. */
    public int openCount() {
        return (int) slots.values().stream().filter(s -> s.connection != null && s.connection.isOpen()).count();
    }

    @Override
    public void close() {
        closed = true;
        for (String key : slots.keySet()) {
            Slot slot = slots.remove(key);
            if (slot != null && slot.connection != null) {
                slot.connection.close();
            }
        }
    }

    private static String key(String host, int port, String user) {
        return user + "@" + host.toLowerCase(Locale.ROOT) + ":" + port;
    }
}
