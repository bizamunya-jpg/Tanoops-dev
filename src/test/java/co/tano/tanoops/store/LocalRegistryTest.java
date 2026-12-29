package co.tano.tanoops.store;

import co.tano.tanoops.Posix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.model.ServerInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * apps.json: round trip, replace by name, owner-only, no secrets.
 */
class LocalRegistryTest {

    @TempDir
    Path dir;

    private static LocalRegistry.Entry entry(String name, String host) {
        Environment test = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
                Ports.defaultFor("test"));
        return new LocalRegistry.Entry(new AppConfig(name, "tano/" + name, "/health", List.of(test)),
                new ServerInfo(host, 22, "SHA256:abcDEF123+/", true), "2026-12-23T10:00:00Z");
    }

    @Test
    void roundTripAndReplace() throws Exception {
        Path file = dir.resolve("sub/apps.json");
        LocalRegistry registry = new LocalRegistry(file);
        assertEquals(List.of(), registry.list());

        registry.put(entry("shop", "203.0.113.1"));
        registry.put(entry("blog", "203.0.113.2"));
        registry.put(entry("shop", "203.0.113.9"));

        List<LocalRegistry.Entry> apps = new LocalRegistry(file).list();
        assertEquals(List.of("blog", "shop"), apps.stream().map(e -> e.app().name()).toList());
        assertEquals(entry("shop", "203.0.113.9"), apps.get(1), "records survive JSON unchanged");
        if (Posix.supported(file)) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }

        assertTrue(registry.remove("blog"));
        assertFalse(registry.remove("blog"));
        assertEquals(1, registry.list().size());
        assertTrue(registry.find("shop").isPresent());
        try (var files = Files.list(file.getParent())) {
            assertEquals(1, files.count(), "no temp files left");
        }
    }

    @Test
    void invalidContentIsRefusedWhenRead() throws Exception {
        Path file = dir.resolve("apps.json");
        Files.writeString(file, """
                {"version":1,"apps":[{"app":{"name":"Bad Name","repo":"tano/x","healthPath":"/","environments":[]},
                 "server":{"host":"203.0.113.1","port":22,"fingerprint":null,"prepared":true},"added":"x"}]}
                """);
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> new LocalRegistry(file).list());
    }
}
