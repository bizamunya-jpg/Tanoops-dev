package co.tano.tanoops.ui.common;

import co.tano.tanoops.ssh.HostKeyException;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Asks the user to confirm a server's fingerprint on first connect.
 *
 * <p>A changed key is never accepted from here: it may mean someone is in the middle.
 */
public final class HostKeyDialog {

    private HostKeyDialog() {
    }

    /** First connection: shows the fingerprint; true if the user trusts it. */
    public static boolean confirmNew(Window owner, HostKeyException e) {
        ButtonType trust = new ButtonType("Trust and connect", ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, null, ButtonType.CANCEL, trust);
        alert.initOwner(owner);
        alert.setTitle("New server");
        alert.setHeaderText("First connection to " + e.host() + (e.port() == 22 ? "" : ":" + e.port()));
        TextField fingerprint = new TextField(e.presentedFingerprint());
        fingerprint.setEditable(false);
        fingerprint.getStyleClass().add("mono");
        Label help = new Label("This is the server's fingerprint. If you can, compare it with the one shown in "
                + "GoDaddy's server console (run: ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub). "
                + "TanoOps remembers it and refuses the server if it ever changes.");
        help.setWrapText(true);
        help.setMaxWidth(460);
        alert.getDialogPane().setContent(new VBox(10, fingerprint, help));
        return alert.showAndWait().filter(trust::equals).isPresent();
    }

    /** The server presented a different key than the one remembered: refuse, explain. */
    public static void showChanged(Window owner, HostKeyException e) {
        Alert alert = new Alert(Alert.AlertType.ERROR, null, ButtonType.OK);
        alert.initOwner(owner);
        alert.setTitle("Server key changed");
        alert.setHeaderText(e.host() + " has a different key than before. TanoOps did not connect.");
        Label text = new Label("Expected " + e.expectedFingerprint() + "\nGot      " + e.presentedFingerprint()
                + "\n\nIf the server was rebuilt, remove it under Settings → Known servers and connect again. "
                + "Otherwise someone may be intercepting the connection: ask a lead before going on.");
        text.setWrapText(true);
        text.setMaxWidth(520);
        text.getStyleClass().add("mono");
        alert.getDialogPane().setContent(text);
        alert.showAndWait();
    }
}
