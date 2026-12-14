package co.tano.tanoops.deploy;

/**
 * One server action: run a command, or upload a file without exposing its contents.
 */
public sealed interface Step permits Step.Command, Step.Upload {

    /** A human-readable label shown in the wizard and logs. */
    String label();

    /** Runs a shell command (all values already shell-quoted). */
    record Command(String label, String command, boolean sudo) implements Step {
    }

    /** Uploads content over SFTP; never appears in a command line. */
    record Upload(String label, String remotePath, byte[] content, int mode) implements Step {
    }
}
