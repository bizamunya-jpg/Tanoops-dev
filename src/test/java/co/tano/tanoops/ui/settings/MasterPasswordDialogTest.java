package co.tano.tanoops.ui.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** The new master password must be long enough and typed the same twice. */
class MasterPasswordDialogTest {

    @Test
    void newPasswordRules() {
        assertNull(SettingsController.MasterPasswordDialog.problemWith("correct horse", "correct horse"));
        assertEquals("Use at least 8 characters.", SettingsController.MasterPasswordDialog.problemWith("short", "short"));
        assertEquals("The two new passwords are not the same.",
                SettingsController.MasterPasswordDialog.problemWith("correct horse", "correct hose"));
    }
}
