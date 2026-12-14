package co.tano.tanoops.model;

/**
 * A server: host, SSH port, fingerprint, and whether it has been prepared.
 */
public record ServerInfo(String host, int port, String fingerprint, boolean prepared) {

    // TODO
}
