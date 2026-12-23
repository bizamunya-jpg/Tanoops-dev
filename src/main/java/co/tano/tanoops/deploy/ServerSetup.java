package co.tano.tanoops.deploy;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Steps to install the key, prepare the server and turn off password login.
 *
 * <p>Order (see {@code ServerService}): {@link #prepare} over the root-password connection,
 * then log in again with the key, and only then {@link #disablePasswordLogin()}.
 */
public final class ServerSetup {

    /** Exit code of {@code prepare-server.sh} when the server is not suitable (nothing was changed). */
    public static final int EXIT_UNSUITABLE = 2;

    /** Same rule as the script: {@code ssh-ed25519 <base64> <one-word comment>}. */
    private static final Pattern KEY_LINE = Pattern.compile("ssh-ed25519 [A-Za-z0-9+/]+=* [A-Za-z0-9._@-]+");

    private ServerSetup() {
    }

    /** Installs everything and adds {@code publicKeyLine} for root and deploy. */
    public static Step.Script prepare(String publicKeyLine) {
        if (publicKeyLine == null || !KEY_LINE.matcher(publicKeyLine).matches()) {
            throw new IllegalArgumentException("Not an ed25519 public key line: " + publicKeyLine);
        }
        return new Step.Script("Prepare the server", "prepare-server.sh", List.of(publicKeyLine), true);
    }

    /** Keys only from now on. Run only after a key login has worked. */
    public static Step.Script disablePasswordLogin() {
        return new Step.Script("Turn off password login", "disable-password-login.sh", List.of(), true);
    }
}
