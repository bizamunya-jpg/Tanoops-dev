package co.tano.tanoops.ui.wizard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.ui.common.ConfirmDialog;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/**
 * What the wizard suggests; the suggestions pass the models' own validation.
 */
class WizardDefaultsTest {

    @ParameterizedTest
    @CsvSource({
            "tano/shop, tano/shop",
            "https://github.com/tano/shop, tano/shop",
            "https://github.com/tano/shop.git, tano/shop",
            "https://github.com/tano/shop/tree/main/src, tano/shop",
            "git@github.com:tano/shop.git, tano/shop",
            "github.com/tano/shop/, tano/shop",
            "'  tano/my.site  ', tano/my.site"})
    void readsRepositories(String input, String repo) {
        assertEquals(Optional.of(repo), WizardDefaults.repo(input));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "shop", "https://gitlab.com/tano/shop", "tano/shop; rm", "a/b/c"})
    void refusesOtherInput(String input) {
        assertEquals(Optional.empty(), WizardDefaults.repo(input));
    }

    @ParameterizedTest
    @CsvSource({"tano/Shop_Front, shop-front", "tano/2fast, fast", "tano/x, appx", "tano/my.site, my-site"})
    void appNamesAreValid(String repo, String name) {
        assertEquals(name, WizardDefaults.appName(repo));
        new AppConfig(name, repo, "/health", List.of());
    }

    @Test
    void longNamesAreCut() {
        String name = WizardDefaults.appName("tano/" + "a-".repeat(30));
        assertTrue(name.length() <= 40 && !name.endsWith("-"), name);
        new AppConfig(name, "tano/x", "/", List.of());
    }

    @Test
    void domainsFollowTheScheme() {
        for (String env : Environment.NAMES) {
            new Environment(env, WizardDefaults.branch(env), WizardDefaults.frontendDomain(env, " MyApp.co.zw "),
                    WizardDefaults.backendDomain(env, "myapp.co.zw"), Ports.defaultFor(env));
        }
        assertEquals("myapp.co.zw", WizardDefaults.frontendDomain("prod", "myapp.co.zw"));
        assertEquals("api.staging.myapp.co.zw", WizardDefaults.backendDomain("staging", "myapp.co.zw"));
        assertEquals("main", WizardDefaults.branch("prod"));
    }

    @Test
    void secretLookingNames() {
        for (String n : List.of("SECRET_KEY", "DB_PASSWORD", "GITHUB_TOKEN", "STRIPE_KEY", "DATABASE_URL")) {
            assertTrue(WizardDefaults.looksSecret(n), n);
        }
        for (String n : List.of("DEBUG", "NODE_ENV", "PUBLIC_URL", "KEYBOARD_LAYOUT")) {
            assertFalse(WizardDefaults.looksSecret(n), n);
        }
    }

    @Test
    void typedConfirmationMustMatchExactly() {
        assertTrue(ConfirmDialog.matches("shop", " shop "));
        assertFalse(ConfirmDialog.matches("shop", "Shop"));
        assertFalse(ConfirmDialog.matches("shop", null));
    }
}
