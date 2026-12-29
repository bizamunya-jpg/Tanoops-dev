package co.tano.tanoops.model;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Environment and AppConfig refuse values that would be unsafe or meaningless on a server.
 */
class ModelValidationTest {

    // ---- Helpers: build a valid object, changing only the value under test ----

    private static Environment env(String branch, String frontendDomain) {
        return new Environment("test", branch, frontendDomain, "api.test.example.com", Ports.defaultFor("test"));
    }

    private static AppConfig app(String name, String healthPath) {
        return new AppConfig(name, "tano/demo-app", healthPath, List.of());
    }

    // ---- Branch names ----

    @ParameterizedTest
    @ValueSource(strings = {"main", "develop", "release/1.2", "feature/login-page", "hotfix_42"})
    void acceptsNormalBranchNames(String branch) {
        assertDoesNotThrow(() -> env(branch, "test.example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",                  // empty
            "-rf",               // looks like a command option
            "main; rm -rf /",    // shell injection
            "feature branch",    // space
            "release/../main",   // ".." is not allowed by git
            "/main",             // starts with /
            "main/",             // ends with /
            "main.lock",         // reserved by git
            "a//b",              // empty path segment
            "$(whoami)"          // shell substitution
    })
    void refusesUnsafeBranchNames(String branch) {
        assertThrows(IllegalArgumentException.class, () -> env(branch, "test.example.com"));
    }

    // ---- Domains ----

    @ParameterizedTest
    @ValueSource(strings = {"example.com", "test.example.com", "my-app.tano.co.za", "a1.b2.io"})
    void acceptsNormalDomains(String domain) {
        assertDoesNotThrow(() -> env("main", domain));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",                     // empty
            "localhost",            // needs at least one dot for certbot
            "-bad.example.com",     // label starts with -
            "bad-.example.com",     // label ends with -
            "exa mple.com",         // space
            "example..com",         // empty label
            "https://example.com",  // a URL, not a domain
            "example.com/path",     // path
            "example.com;reboot"    // shell injection
    })
    void refusesBadDomains(String domain) {
        assertThrows(IllegalArgumentException.class, () -> env("main", domain));
    }

    @Test
    void storesDomainsInLowerCase() {
        assertEquals("test.example.com", env("main", "Test.Example.COM").frontendDomain());
    }

    // ---- App names ----

    @ParameterizedTest
    @ValueSource(strings = {"demo", "tano-shop", "app2"})
    void acceptsNormalAppNames(String name) {
        assertDoesNotThrow(() -> app(name, "/health"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a", "Demo", "2app", "my_app", "my app", "app-", "../etc"})
    void refusesBadAppNames(String name) {
        assertThrows(IllegalArgumentException.class, () -> app(name, "/health"));
    }

    // ---- Health paths ----

    @ParameterizedTest
    @ValueSource(strings = {"/", "/health", "/api/health", "/healthz.json"})
    void acceptsNormalHealthPaths(String path) {
        assertDoesNotThrow(() -> app("demo", path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "health", "/health check", "/health;reboot", "http://x/health"})
    void refusesBadHealthPaths(String path) {
        assertThrows(IllegalArgumentException.class, () -> app("demo", path));
    }

    // ---- Repositories ----

    @ParameterizedTest
    @ValueSource(strings = {"tano", "tano/", "/app", "tano/app.git", "tano/app/x", "tano/my app", "tano/$(id)", "-x y/z"})
    void refusesBadRepositories(String repo) {
        assertThrows(IllegalArgumentException.class, () -> new AppConfig("demo", repo, "/health", List.of()));
    }

    @Test
    void refusesAnEnvironmentListedTwice() {
        Environment a = env("main", "test.example.com");
        Environment b = new Environment("test", "dev", "x.example.com", "api.x.example.com", new Ports(3300, 8300));
        assertThrows(IllegalArgumentException.class, () -> new AppConfig("demo", "tano/demo", "/", List.of(a, b)));
        assertEquals("git@github.com:tano/demo-app.git", app("demo", "/").sshUrl());
    }
}
