package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.ssh.HostKeyException;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.HostKeyDialog;
import java.util.Arrays;
import javafx.fxml.FXML;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;

/**
 * Wizard page: Enter the VPS IP and root password; confirm its fingerprint.
 *
 * <p>Next logs in. A new server's fingerprint is shown for confirmation first; a changed
 * one is refused. With "already prepared", TanoOps logs in with the user's key and skips
 * Check and Prepare.
 */
public class ServerPageController implements WizardPage {

    @FXML private TextField hostField;
    @FXML private TextField portField;
    @FXML private Label passwordLabel;
    @FXML private PasswordField passwordField;
    @FXML private Label passwordHelp;
    @FXML private CheckBox preparedBox;

    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
        preparedBox.selectedProperty().addListener((o, was, prepared) -> {
            for (var node : java.util.List.of(passwordLabel, passwordField, passwordHelp)) {
                node.setVisible(!prepared);
                node.setManaged(!prepared);
            }
        });
    }

    @Override
    public void shown() {
        hostField.requestFocus();
    }

    @Override
    public void next(Runnable proceed) {
        ServerInfo server;
        try {
            server = new ServerInfo(hostField.getText(), port(), null, false);
        } catch (IllegalArgumentException e) {
            wizard.fail(e.getMessage());
            return;
        }
        boolean byKey = preparedBox.isSelected();
        if (!byKey && passwordField.getText().isEmpty()) {
            wizard.fail("Enter the root password from GoDaddy.");
            return;
        }
        connect(server, byKey, proceed);
    }

    private void connect(ServerInfo server, boolean byKey, Runnable proceed) {
        ServerService servers = wizard.context().servers();
        char[] password = passwordField.getText().toCharArray();
        wizard.log("── Connecting to " + server.host() + ":" + server.port() + (byKey ? " with your key" : " as root"));
        wizard.run("Connecting to " + server.host() + "…", () -> {
            try {
                return byKey ? servers.connectWithKey(server) : servers.connectWithPassword(server, password);
            } finally {
                Arrays.fill(password, '\0');
            }
        }, connection -> connected(server, byKey, connection, proceed), error -> {
            if (error instanceof HostKeyException e && e.status() == HostKeyStore.Status.UNKNOWN) {
                if (HostKeyDialog.confirmNew(wizard.window(), e)) {
                    servers.trust(server, e.presentedFingerprint());
                    connect(server, byKey, proceed);
                } else {
                    wizard.status("Not connected: the fingerprint was not confirmed.");
                }
            } else if (error instanceof HostKeyException e) {
                HostKeyDialog.showChanged(wizard.window(), e);
                wizard.fail(e.getMessage());
            } else {
                wizard.fail(Errors.describe(error));
            }
        });
    }

    private void connected(ServerInfo server, boolean byKey, SshConnection connection, Runnable proceed) {
        WizardState state = wizard.state();
        String fingerprint = wizard.context().hostKeys().fingerprint(server.host(), server.port()).orElse(null);
        state.server = byKey ? server.withFingerprint(fingerprint).asPrepared() : server.withFingerprint(fingerprint);
        state.connection(connection, byKey);
        state.report = null;
        if (byKey) {
            passwordField.clear();
            wizard.log("Logged in with your key; the server is already prepared.");
            wizard.skip(Page.CHECK, Page.PREPARE);
        } else {
            wizard.log("Logged in as root.");
        }
        proceed.run();
    }

    private int port() {
        try {
            return Integer.parseInt(portField.getText().strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("The SSH port must be a number (usually 22).");
        }
    }
}
