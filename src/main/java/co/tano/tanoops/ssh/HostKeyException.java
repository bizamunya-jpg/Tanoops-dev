package co.tano.tanoops.ssh;

import java.io.IOException;

/**
 * The server's key was not accepted: either it has never been confirmed ({@code UNKNOWN},
 * show the fingerprint and ask the user), or it differs from the confirmed one
 * ({@code CHANGED}, refuse and warn).
 */
public final class HostKeyException extends IOException {

    private final String host;
    private final int port;
    private final HostKeyStore.Status status;
    private final String presented;
    private final String expected;

    HostKeyException(String host, int port, HostKeyStore.Status status, String presented, String expected) {
        super(message(host, port, status, presented, expected));
        this.host = host;
        this.port = port;
        this.status = status;
        this.presented = presented;
        this.expected = expected;
    }

    private static String message(String host, int port, HostKeyStore.Status status, String presented,
            String expected) {
        return status == HostKeyStore.Status.CHANGED
                ? "The key of " + host + ":" + port + " has CHANGED (was " + expected + ", now " + presented
                        + "). This can mean someone is intercepting the connection; it was refused."
                : "The key of " + host + ":" + port + " is not yet trusted: " + presented;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public HostKeyStore.Status status() {
        return status;
    }

    /** Fingerprint of the key the server presented. */
    public String presentedFingerprint() {
        return presented;
    }

    /** Fingerprint confirmed earlier, or {@code null} when the server is unknown. */
    public String expectedFingerprint() {
        return expected;
    }
}
