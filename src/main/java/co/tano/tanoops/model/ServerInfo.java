package co.tano.tanoops.model;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A server: host, SSH port, fingerprint, and whether it has been prepared.
 */
public record ServerInfo(String host, int port, String fingerprint, boolean prepared) {

    /** A host name (labels of letters, digits, -) or an IPv4 address. */
    private static final Pattern HOST = Pattern.compile(
            "([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*");
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern FINGERPRINT = Pattern.compile("SHA256:[A-Za-z0-9+/]+=*");

    public ServerInfo {
        Objects.requireNonNull(host, "host");
        host = checkHost(host.strip());
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("SSH port must be 1-65535: " + port);
        }
        if (fingerprint != null && !FINGERPRINT.matcher(fingerprint).matches()) {
            throw new IllegalArgumentException("Not a SHA256 fingerprint: " + fingerprint);
        }
    }

    /** A server just entered in the wizard: port 22, nothing known yet. */
    public static ServerInfo of(String host) {
        return new ServerInfo(host, 22, null, false);
    }

    public ServerInfo withFingerprint(String fp) {
        return new ServerInfo(host, port, fp, prepared);
    }

    public ServerInfo asPrepared() {
        return new ServerInfo(host, port, fingerprint, true);
    }

    private static String checkHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        var ip = IPV4.matcher(lower);
        if (ip.matches()) {
            for (int i = 1; i <= 4; i++) {
                if (Integer.parseInt(ip.group(i)) > 255) {
                    throw new IllegalArgumentException("Not a valid IP address: " + host);
                }
            }
            return lower;
        }
        if (lower.length() > 253 || !HOST.matcher(lower).matches() || lower.chars().allMatch(c -> c == '.' || Character.isDigit(c))) {
            throw new IllegalArgumentException("Not a valid server address: " + host);
        }
        return lower;
    }
}
