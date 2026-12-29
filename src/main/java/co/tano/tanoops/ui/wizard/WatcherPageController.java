package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.Environment;
import co.tano.tanoops.ui.common.Errors;
import javafx.fxml.FXML;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

/**
 * Wizard page: Install and start the branch watcher.
 *
 * <p>Starts by itself when shown: installing it changes nothing the person has not
 * already agreed to.
 */
public class WatcherPageController implements WizardPage {

    @FXML private Label result;
    @FXML private VBox branches;

    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
    }

    @Override
    public void shown() {
        WizardState state = wizard.state();
        branches.getChildren().clear();
        for (Environment env : state.environments()) {
            branches.getChildren().add(new Label("• a push to " + env.branch() + " deploys "
                    + (env.name().equals("prod") ? "production" : env.name())));
        }
        if (state.watcherInstalled) {
            showDone();
        } else {
            install();
        }
    }

    private void install() {
        WizardState state = wizard.state();
        wizard.canNext(false);
        result.setText("");
        wizard.run("Installing the watcher…", () -> {
            wizard.context().deploys().installWatcher(state.keyConnection(wizard.context().servers()), wizard::log);
            return null;
        }, done -> {
            state.watcherInstalled = true;
            showDone();
        }, error -> {
            wizard.fail(Errors.describe(error));
            wizard.retry(this::install);
        });
    }

    private void showDone() {
        result.setText("✓ The watcher is running. From now on:");
        wizard.canNext(true);
    }
}
