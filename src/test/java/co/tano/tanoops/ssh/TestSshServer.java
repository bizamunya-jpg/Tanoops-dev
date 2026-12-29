package co.tano.tanoops.ssh;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.sshd.common.AttributeRepository.AttributeKey;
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
 *   <li>{@code cat} – copies stdin to stdout</li>
 *   <li>{@code bash -s -- ARGS} – reads the script from stdin and hands it to the
 *       {@link ScriptHandler} (see {@link #onScript})</li>
 * </ul>
 *
 * <p>With an SFTP root, it also serves SFTP; remote "/x" is {@code root/x}. Every exec
 * command received is kept in {@link #commands()}, and in {@link #execLog()} prefixed
 * with how the session logged in ({@code password:} or {@code key:}).
 */
public final class TestSshServer implements AutoCloseable {

    public static final String USER = "root";
    public static final String PASSWORD = "s3cret-root";

    private final SshServer server;
    private final SimpleGeneratorHostKeyProvider hostKey = new SimpleGeneratorHostKeyProvider();
    private final List<String> commands = new CopyOnWriteArrayList<>();
    private final List<String> execLog = new CopyOnWriteArrayList<>();
    private volatile ScriptHandler scripts = (script, args, out) -> {
        out.println("script of " + script.length() + " chars, args " + args);
        return 0;
    };

    private static final AttributeKey<String> AUTH = new AttributeKey<>();

    /** Answers any other command: returns the exit code, or null for "unknown command" (127). */
    @FunctionalInterface
    public interface CommandHandler {
        Integer run(String command, PrintStream out) throws IOException;
    }

    private volatile CommandHandler otherCommands = (command, out) -> null;

    /** Plays the part of bash for {@code bash -s}: prints output and returns the exit code. */
    @FunctionalInterface
    public interface ScriptHandler {
        int run(String script, List<String> args, PrintStream out);
    }

    /** Starts a server that accepts {@link #PASSWORD} and, if given, {@code key}. */
    public TestSshServer(KeyPair key) throws IOException {
        this(key, null);
    }

    /** As above, and serves SFTP from {@code sftpRoot} if it is not null. */
    public TestSshServer(KeyPair key, Path sftpRoot) throws IOException {
        server = SshServer.setUpDefaultServer();
        server.setHost("localhost");
        server.setPort(0);
        server.setKeyPairProvider(hostKey);
        server.setPasswordAuthenticator((user, pw, s) -> {
            boolean ok = USER.equals(user) && PASSWORD.equals(pw);
            if (ok) {
                s.setAttribute(AUTH, "password");
            }
            return ok;
        });
        server.setPublickeyAuthenticator((user, offered, s) -> {
            boolean ok = key != null && USER.equals(user) && KeyUtils.compareKeys(key.getPublic(), offered);
            if (ok) {
                s.setAttribute(AUTH, "key");
            }
            return ok;
        });
        server.setCommandFactory((channel, command) -> {
            commands.add(command);
            execLog.add(channel.getSession().getAttribute(AUTH) + ": " + command);
            return new FakeCommand(command, this);
        });
        if (sftpRoot != null) {
            server.setFileSystemFactory(new VirtualFileSystemFactory(sftpRoot));
            server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        }
        server.start();
    }

    public int port() {
        return server.getPort();
    }

    public List<String> commands() {
        return commands;
    }

    public List<String> execLog() {
        return execLog;
    }

    public void onCommand(CommandHandler handler) {
        otherCommands = handler;
    }

    public void onScript(ScriptHandler handler) {
        scripts = handler;
    }

    public PublicKey hostKey() {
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

        private final TestSshServer owner;

        FakeCommand(String command, TestSshServer owner) {
            super(command, null);
            this.owner = owner;
        }

        @Override
        public void run() {
            if (getCommand().startsWith("bash -s --")) {
                runScript();
                return;
            }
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
                    case "cat" -> getInputStream().transferTo(out);
                    default -> {
                        PrintStream printer = new PrintStream(out, true, StandardCharsets.UTF_8);
                        Integer handled = owner.otherCommands.run(getCommand(), printer);
                        printer.flush();
                        if (handled == null) {
                            print(getErrorStream(), "unknown command\n");
                            exit = 127;
                        } else {
                            exit = handled;
                        }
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

        private void runScript() {
            int exit;
            try {
                String script = new String(getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                PrintStream out = new PrintStream(getOutputStream(), true, StandardCharsets.UTF_8);
                exit = owner.scripts.run(script, unquote(getCommand().substring("bash -s --".length())), out);
                out.flush();
            } catch (IOException e) {
                exit = 1;
            }
            onExit(exit);
        }

        /** Splits {@code 'a' 'b'\''c'} back into words (only the quoting Shell.quote produces). */
        static List<String> unquote(String text) {
            List<String> words = new ArrayList<>();
            StringBuilder word = null;
            boolean quoted = false;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quoted) {
                    if (c == '\'') {
                        quoted = false;
                    } else {
                        word.append(c);
                    }
                } else if (c == '\'') {
                    quoted = true;
                    word = word == null ? new StringBuilder() : word;
                } else if (c == '\\' && i + 1 < text.length()) {
                    word = word == null ? new StringBuilder() : word;
                    word.append(text.charAt(++i));
                } else if (c == ' ') {
                    if (word != null) {
                        words.add(word.toString());
                        word = null;
                    }
                } else {
                    word = word == null ? new StringBuilder() : word;
                    word.append(c);
                }
            }
            if (word != null) {
                words.add(word.toString());
            }
            return words;
        }

        private static void print(OutputStream out, String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }
}
