package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ui.common.Errors;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;

/**
 * Wizard page: Install key, Docker, nginx, certbot, firewall; create the deploy account.
 *
 * <p>Changes the server, so it starts only on the button. On success the wizard switches
 * to a key login; the password connection is closed.
 */
public class PreparePageController implements WizardPage {

    private record Prepared(ServerInfo server, SshConnection keyConnection) {
    }

    @FXML private Button prepareButton;
    @FXML private Label result;

    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
    }

    @Override
    public void shown() {
        boolean done = wizard.state().prepared();
        prepareButton.setDisable(done);
        result.setText(done ? "✓ Prepared. Password login is off; TanoOps uses your key from now on." : "");
        wizard.canNext(done);
    }

    @FXML
    private void prepare() {
        WizardState state = wizard.state();
        ServerService servers = wizard.context().servers();
        prepareButton.setDisable(true);
        wizard.run("Preparing the server (a few minutes)…", () -> {
            ServerInfo prepared = servers.prepare(state.passwordConnection(), state.server, wizard::log);
            return new Prepared(prepared, servers.connectWithKey(prepared));
        }, p -> {
            state.server = p.server();
            state.connection(p.keyConnection(), true);
            wizard.log("Prepared. Logged in again with your key.");
            shown();
        }, error -> {
            prepareButton.setDisable(false);
            wizard.fail(Errors.describe(error));
            wizard.retry(this::prepare);
        });
    }
}
