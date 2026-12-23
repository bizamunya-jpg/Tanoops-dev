package co.tano.tanoops.util;

/**
 * Safe shell quoting and sudo helpers.
 */
public final class Shell {

    private Shell() {
    }

    /** Single-quotes a value for POSIX shells. */
    public static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * Prefixes {@code command} with {@code sudo -n} (never prompts: fails at once if a
     * password would be needed) when {@code sudo} is true.
     */
    public static String sudo(String command, boolean sudo) {
        return sudo ? "sudo -n " + command : command;
    }
}
