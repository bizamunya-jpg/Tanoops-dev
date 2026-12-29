package co.tano.tanoops.ui.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** What the Add existing app dialog accepts before it connects. */
class AddExistingDialogTest {

    @Test
    void addressAndPortAreChecked() {
        assertNull(AddExistingDialog.problemWith(" 203.0.113.10 ", "22"));
        assertNull(AddExistingDialog.problemWith("vps.example.com", "2222"));
        assertEquals("The SSH port must be a number.", AddExistingDialog.problemWith("203.0.113.10", "ssh"));
        assertNotNull(AddExistingDialog.problemWith("203.0.113.10", "0"));
        assertNotNull(AddExistingDialog.problemWith("", "22"));
        assertNotNull(AddExistingDialog.problemWith("300.1.1.1", "22"));
        assertNotNull(AddExistingDialog.problemWith("host;rm -rf", "22"));
    }
}
