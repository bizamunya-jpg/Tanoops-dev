package co.tano.tanoops.deploy;

import co.tano.tanoops.util.Resources;
import co.tano.tanoops.util.Shell;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * One server action: run a command, run a bundled script, or upload a file without
 * exposing its contents.
 */
public sealed interface Step permits Step.Command, Step.Script, Step.Upload {

    /** A human-readable label shown in the wizard and logs. */
    String label();

    /** Runs a shell command (all values already shell-quoted). */
    record Command(String label, String command, boolean sudo) implements Step {
    }

    /**
     * Runs a bundled script from {@code resources/scripts/} with {@code bash -s}: the script
     * travels on stdin, nothing is left on the server. Arguments are quoted here.
     */
    record Script(String label, String name, List<String> args, boolean sudo) implements Step {

        public Script {
            Objects.requireNonNull(name, "name");
            args = List.copyOf(args);
        }

        /** {@code bash -s -- 'arg1' 'arg2'}. */
        public String command() {
            StringBuilder command = new StringBuilder("bash -s --");
            for (String arg : args) {
                command.append(' ').append(Shell.quote(arg));
            }
            return command.toString();
        }

        /** The script text (LF line endings). */
        public byte[] text() {
            return Resources.script(name).getBytes(StandardCharsets.UTF_8);
        }
    }

    /** Uploads content over SFTP; never appears in a command line. */
    record Upload(String label, String remotePath, byte[] content, int mode) implements Step {

        @Override
        public String toString() {
            return "Upload[" + label + " → " + remotePath + ", " + content.length + " bytes]"; // never the content
        }
    }
}
