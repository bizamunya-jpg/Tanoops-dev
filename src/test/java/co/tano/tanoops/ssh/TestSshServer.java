package co.tano.tanoops.ssh;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.command.AbstractCommandSupport;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

/**
 * An in-process SSH server for tests. It does not run a real shell (so tests behave the
 * same on Windows); it understands a few made-up commands:
 *
 * <ul>
 *   <li>{@code echo WORDS} – prints WORDS</li>
 *   <li>{@code fail N} – prints "oops" on stderr, exits with N</li>
 *   <li>{@code lines N} – prints "line 1" … "line N"</li>
 *   <li>{@code sleep MS} – waits</li>
 *   <li>{@code partial} – prints text without a final newline</li>
 * </ul>
 *
 * <p>With an SFTP root, it also serves SFTP; remote "/x" is {@code root/x}. Every exec
 * command received is kept in {@link #commands()}.
 */
final class TestSshServer implements AutoCloseable {

    static final String USER = "root";
    static final String PASSWORD = "s3cret-root";

    private final SshServer server;
    private final SimpleGeneratorHostKeyProvider hostKey = new SimpleGeneratorHostKeyProvider();
    private final List<String> commands = new CopyOnWriteArrayList<>();

    /** Starts a server that accepts {@link #PASSWORD} and, if given, {@code key}. */
    TestSshServer(KeyPair key) throws IOException {
        this(key, null);
    }

    /** As above, and serves SFTP from {@code sftpRoot} if it is not null. */
    TestSshServer(KeyPair key, Path sftpRoot) throws IOException {
        server = SshServer.setUpDefaultServer();
        server.setHost("localhost");
        server.setPort(0);
        server.setKeyPairProvider(hostKey);
        server.setPasswordAuthenticator((user, pw, s) -> USER.equals(user) && PASSWORD.equals(pw));
        server.setPublickeyAuthenticator((user, offered, s) ->
                key != null && USER.equals(user) && KeyUtils.compareKeys(key.getPublic(), offered));
        server.setCommandFactory((channel, command) -> {
            commands.add(command);
            return new FakeCommand(command);
        });
        if (sftpRoot != null) {
            server.setFileSystemFactory(new VirtualFileSystemFactory(sftpRoot));
            server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        }
        server.start();
    }

    int port() {
        return server.getPort();
    }

    List<String> commands() {
        return commands;
    }

    PublicKey hostKey() {
        try {
            return hostKey.loadKeys(null).iterator().next().getPublic();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    private static final class FakeCommand extends AbstractCommandSupport {

        FakeCommand(String command) {
            super(command, null);
        }

        @Override
        public void run() {
            List<String> words = List.of(getCommand().split(" ", 2));
            String arg = words.size() > 1 ? words.get(1) : "";
            int exit = 0;
            try {
                OutputStream out = getOutputStream();
                switch (words.get(0)) {
                    case "echo" -> print(out, arg + "\n");
                    case "fail" -> {
                        print(getErrorStream(), "oops\n");
                        exit = Integer.parseInt(arg);
                    }
                    case "lines" -> {
                        StringBuilder text = new StringBuilder();
                        for (int i = 1; i <= Integer.parseInt(arg); i++) {
                            text.append("line ").append(i).append('\n');
                            if (text.length() > 8192) {
                                print(out, text.toString());
                                text.setLength(0);
                            }
                        }
                        print(out, text.toString());
                    }
                    case "sleep" -> Thread.sleep(Long.parseLong(arg));
                    case "partial" -> print(out, "first\nno newline");
                    default -> {
                        print(getErrorStream(), "unknown command\n");
                        exit = 127;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exit = 130;
            } catch (IOException e) {
                exit = 1;
            }
            onExit(exit);
        }

        private static void print(OutputStream out, String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }
}
