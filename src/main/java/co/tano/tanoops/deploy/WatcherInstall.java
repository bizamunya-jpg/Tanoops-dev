package co.tano.tanoops.deploy;

import co.tano.tanoops.util.Resources;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Steps to install the watcher service.
 *
 * <p>The watcher script itself is installed by {@link DeployPlan#installTools}; this adds
 * the systemd unit and (re)starts it.
 */
public final class WatcherInstall {

    public static final String UNIT = "tanoops-watcher.service";
    public static final String UNIT_PATH = "/etc/systemd/system/" + UNIT;

    private WatcherInstall() {
    }

    public static List<Step> steps() {
        byte[] unit = Resources.script(UNIT).getBytes(StandardCharsets.UTF_8);
        return List.of(
                new Step.Upload("Install the watcher service", UNIT_PATH, unit, 0644),
                new Step.Command("Start the watcher",
                        "systemctl daemon-reload && systemctl enable --quiet " + UNIT
                                + " && systemctl restart " + UNIT + " && systemctl is-active " + UNIT, true));
    }
}
