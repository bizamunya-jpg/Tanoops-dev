package co.tano.tanoops.ssh;

import java.io.IOException;
import java.time.Duration;

/**
 * A remote command ran longer than allowed and was stopped.
 */
public final class CommandTimeoutException extends IOException {

    CommandTimeoutException(String label, Duration timeout) {
        super("Stopped after " + timeout.toSeconds() + " s: " + label);
    }
}
