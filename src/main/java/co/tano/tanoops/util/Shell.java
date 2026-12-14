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
}
