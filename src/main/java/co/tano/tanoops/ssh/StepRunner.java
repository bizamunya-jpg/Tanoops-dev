package co.tano.tanoops.ssh;

import co.tano.tanoops.deploy.Step;
import co.tano.tanoops.util.Shell;
import java.io.IOException;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * Runs {@link Step}s on a connection: {@code deploy/} decides what to run, this decides how.
 */
public final class StepRunner {

    private final SftpUploader uploader;

    public StepRunner(SftpUploader uploader) {
        this.uploader = uploader;
    }

    /**
     * Runs one step and returns its exit code (0 for a finished upload).
     *
     * @param user the user the connection is logged in as; root needs no {@code sudo}
     */
    public int run(SshConnection connection, String user, Step step, Consumer<String> onLine, Duration timeout)
            throws IOException {
        return switch (step) {
            case Step.Command c -> connection.run(asUser(c.command(), c.sudo(), user), onLine, timeout);
            case Step.Script s -> connection.run(Shell.sudo(s.command(), s.sudo() && !isRoot(user)), s.text(),
                    onLine, timeout);
            case Step.Upload u -> {
                uploader.upload(connection, u);
                yield 0;
            }
        };
    }

    static String asUser(String command, boolean sudo, String user) {
        return sudo && !isRoot(user) ? Shell.sudo("bash -c " + Shell.quote(command), true) : command;
    }

    private static boolean isRoot(String user) {
        return "root".equals(user);
    }
}
