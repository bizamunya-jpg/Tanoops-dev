package co.tano.tanoops.store;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.ServerInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The apps this person can see (~/.tanoops/apps.json, never secrets).
 *
 * <p>Holds each app's configuration and its server (host, port, fingerprint). {@code .env}
 * values are never stored here. Writes are atomic and the file is owner-only.
 */
public final class LocalRegistry {

    /** One app and its server. {@code added} is an ISO-8601 time. */
    public record Entry(AppConfig app, ServerInfo server, String added) {
        public Entry {
            Objects.requireNonNull(app, "app");
            Objects.requireNonNull(server, "server");
        }
    }

    private record FileFormat(int version, List<Entry> apps) {
    }

    private static final int VERSION = 1;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private final Path file;

    public LocalRegistry(Path file) {
        this.file = file;
    }

    public static LocalRegistry inUserHome() {
        return new LocalRegistry(Path.of(System.getProperty("user.home"), ".tanoops", "apps.json"));
    }

    /** All apps, by name. A missing file means none yet. */
    public synchronized List<Entry> list() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        FileFormat data = JSON.readValue(file.toFile(), new TypeReference<FileFormat>() { });
        if (data.version() > VERSION) {
            throw new IOException(file + " was written by a newer TanoOps; update TanoOps to read it.");
        }
        List<Entry> apps = new ArrayList<>(data.apps() == null ? List.of() : data.apps());
        apps.sort(Comparator.comparing(e -> e.app().name()));
        return List.copyOf(apps);
    }

    public synchronized Optional<Entry> find(String appName) throws IOException {
        return list().stream().filter(e -> e.app().name().equals(appName)).findFirst();
    }

    /** Adds the app, or replaces the one with the same name. */
    public synchronized void put(Entry entry) throws IOException {
        List<Entry> apps = new ArrayList<>(list());
        apps.removeIf(e -> e.app().name().equals(entry.app().name()));
        apps.add(entry);
        write(apps);
    }

    /** @return true if it was there */
    public synchronized boolean remove(String appName) throws IOException {
        List<Entry> apps = new ArrayList<>(list());
        boolean removed = apps.removeIf(e -> e.app().name().equals(appName));
        if (removed) {
            write(apps);
        }
        return removed;
    }

    private void write(List<Entry> apps) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "apps", ".tmp");
        try {
            ownerOnly(tmp);
            JSON.writeValue(tmp.toFile(), new FileFormat(VERSION, apps));
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void ownerOnly(Path path) throws IOException {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows: the user profile folder is already private.
        }
    }
}
