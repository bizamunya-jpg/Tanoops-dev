package co.tano.tanoops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Quoting, validation, ports, nginx config, server check, bash syntax.
 */
class ShellAndModelTest {

    @Test
    void quotesSingleQuotes() {
        assertEquals("'it'\\''s'", co.tano.tanoops.util.Shell.quote("it's"));
    }

    @Test
    void defaultPortsFollowScheme() {
        assertEquals(new co.tano.tanoops.model.Ports(3000, 8000), co.tano.tanoops.model.Ports.defaultFor("prod"));
    }
}
