package co.tano.tanoops.ssh;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;

/**
 * A logged-in SSH session. Commands run one channel each, so several may run at once.
 */
public final class SshConnection implements AutoCloseable {

    /** Exit code reported when the command ended without one (e.g. killed by a signal). */
    public static final int NO_EXIT_CODE = -1;

    private final String name;
    private final ClientSession session;
    private final Set<ChannelExec> running = ConcurrentHashMap.newKeySet();
    private final Set<ChannelExec> cancelled = ConcurrentHashMap.newKeySet();

    SshConnection(String name, ClientSession session) {
        this.name = name;
        this.session = session;
    }

    /**
     * Runs {@code command} and returns its exit code. Output (stdout and stderr) is
     * delivered line by line, with secrets masked, to {@code onLine} as it arrives.
     *
     * @throws CommandTimeoutException if it runs longer than {@code timeout}; it is stopped
     * @throws CancellationException if {@link #cancel()} was called while it ran
     */
    public int run(String command, Consumer<String> onLine, Duration timeout) throws IOException {
        return run(command, null, onLine, timeout);
    }

    /**
     * As {@link #run(String, Consumer, Duration)}, sending {@code stdin} to the command
     * (e.g. a script for {@code bash -s}); end of input follows it.
     */
    public int run(String command, byte[] stdin, Consumer<String> onLine, Duration timeout) throws IOException {
        Consumer<String> sink = line -> {
            synchronized (onLine) {
                onLine.accept(line);
            }
        };
        ChannelExec channel = session.createExecChannel(command);
        running.add(channel);
        try (channel;
                LineOutputStream out = new LineOutputStream(sink);
                LineOutputStream err = new LineOutputStream(sink)) {
            channel.setOut(out);
            channel.setErr(err);
            if (stdin != null) {
                channel.setIn(new ByteArrayInputStream(stdin));
            }
            channel.open().verify(timeout);
            Set<ClientChannelEvent> events = channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), timeout);
            if (cancelled.remove(channel)) {
                throw new CancellationException("Cancelled: " + firstLine(command));
            }
            if (events.contains(ClientChannelEvent.TIMEOUT)) {
                channel.close(true);
                throw new CommandTimeoutException(firstLine(command), timeout);
            }
            Integer status = channel.getExitStatus();
            return status == null ? NO_EXIT_CODE : status;
        } finally {
            running.remove(channel);
            cancelled.remove(channel);
        }
    }

    /** Stops every command running on this connection; their {@code run} calls throw. */
    public void cancel() {
        for (ChannelExec channel : running) {
            cancelled.add(channel);
            channel.close(true);
        }
    }

    public boolean isOpen() {
        return session.isOpen() && session.isAuthenticated();
    }

    /** For {@link SftpUploader}. */
    ClientSession session() {
        return session;
    }

    @Override
    public void close() {
        cancel();
        session.close(false);
    }

    @Override
    public String toString() {
        return name;
    }

    private static String firstLine(String command) {
        int nl = command.indexOf('\n');
        String first = nl < 0 ? command : command.substring(0, nl) + " …";
        return LineOutputStream.mask(first.length() > 80 ? first.substring(0, 80) + " …" : first);
    }
}
