package co.tano.tanoops.ssh;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.apache.sshd.common.config.keys.KeyUtils;

/**
 * Remembers server fingerprints in ~/.tanoops/known_hosts; refuses changed keys.
 *
 * <p>One line per server: {@code host:port SHA256:fingerprint}. A server is trusted only
 * after the user has confirmed its fingerprint ({@link #trust}); after that, a different
 * key for the same host and port is reported as {@link Status#CHANGED} and never replaced
 * automatically.
 */
public final class HostKeyStore {

    /** What the store knows about a server's key. */
    public enum Status {
        /** The key matches the one the user confirmed. */
        TRUSTED,
        /** No key is stored for this server yet; the user must confirm the fingerprint. */
        UNKNOWN,
        /** A different key was confirmed before: possible attack or reinstalled server. */
        CHANGED
    }

    /** A server whose fingerprint the user confirmed. */
    public record Known(String host, int port, String fingerprint) {
    }

    private final Path file;
    private final Map<String, String> fingerprints = new LinkedHashMap<>();

    /** Uses {@code ~/.tanoops/known_hosts}. */
    public static HostKeyStore inUserHome() {
        return new HostKeyStore(Path.of(System.getProperty("user.home"), ".tanoops", "known_hosts"));
    }

    public HostKeyStore(Path file) {
        this.file = file;
        load();
    }

    /** The SHA-256 fingerprint of {@code key}, as {@code ssh-keygen -l} shows it. */
    public static String fingerprint(PublicKey key) {
        return KeyUtils.getFingerPrint(key);
    }

    public synchronized Status check(String host, int port, PublicKey key) {
        String known = fingerprints.get(id(host, port));
        if (known == null) {
            return Status.UNKNOWN;
        }
        return known.equals(fingerprint(key)) ? Status.TRUSTED : Status.CHANGED;
    }

    /** The fingerprint the user confirmed for this server, if any. */
    public synchronized Optional<String> fingerprint(String host, int port) {
        return Optional.ofNullable(fingerprints.get(id(host, port)));
    }

    /**
     * Records the fingerprint the user confirmed. Refuses to overwrite a different one:
     * a changed key must be removed on purpose with {@link #forget} first.
     */
    public synchronized void trust(String host, int port, String fingerprint) {
        if (!fingerprint.matches("SHA256:[A-Za-z0-9+/]+=*")) {
            throw new IllegalArgumentException("Not a SHA256 fingerprint: " + fingerprint);
        }
        String id = id(host, port);
        String known = fingerprints.get(id);
        if (known != null && !known.equals(fingerprint)) {
            throw new IllegalStateException("A different key is already trusted for " + id);
        }
        if (known == null) {
            fingerprints.put(id, fingerprint);
            save();
        }
    }

    /** Every server the user confirmed, in the order they were first trusted. */
    public synchronized List<Known> list() {
        List<Known> known = new ArrayList<>();
        fingerprints.forEach((id, fp) -> {
            int colon = id.lastIndexOf(':');
            try {
                known.add(new Known(id.substring(0, colon), Integer.parseInt(id.substring(colon + 1)), fp));
            } catch (RuntimeException e) {
                // A hand-edited line TanoOps cannot read; check() never matches it either.
            }
        });
        return List.copyOf(known);
    }

    /** Removes a server's fingerprint, e.g. after its owner confirms it was reinstalled. */
    public synchronized void forget(String host, int port) {
        if (fingerprints.remove(id(host, port)) != null) {
            save();
        }
    }

    private static String id(String host, int port) {
        if (host == null || host.isBlank() || host.chars().anyMatch(c -> c <= ' ')) {
            throw new IllegalArgumentException("Invalid host: " + host);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        return host.toLowerCase(Locale.ROOT) + ":" + port;
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length == 2 && !parts[0].startsWith("#")) {
                    fingerprints.put(parts[0], parts[1]);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    /** Writes a temporary file, then moves it into place so a crash never leaves half a file. */
    private void save() {
        StringBuilder text = new StringBuilder();
        fingerprints.forEach((id, fp) -> text.append(id).append(' ').append(fp).append('\n'));
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            ownerOnly(tmp);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    private static void ownerOnly(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        }
    }
}
