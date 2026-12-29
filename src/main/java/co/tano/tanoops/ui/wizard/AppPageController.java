package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.AppConfig;
import java.util.List;
import java.util.Optional;
import javafx.fxml.FXML;
import javafx.scene.control.TextField;

/**
 * Wizard page: GitHub repository and health path.
 *
 * <p>The app name follows the repository name until the person edits it.
 */
public class AppPageController implements WizardPage {

    @FXML private TextField repoField;
    @FXML private TextField nameField;
    @FXML private TextField healthField;

    private Wizard wizard;
    private boolean nameEdited;
    private boolean filling;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
        repoField.textProperty().addListener((o, a, text) -> {
            if (!nameEdited) {
                filling = true;
                nameField.setText(WizardDefaults.repo(text).map(WizardDefaults::appName).orElse(""));
                filling = false;
            }
        });
        nameField.textProperty().addListener((o, a, text) -> {
            if (!filling) {
                nameEdited = !text.isBlank();
            }
        });
    }

    @Override
    public void shown() {
        repoField.requestFocus();
    }

    @Override
    public void next(Runnable proceed) {
        Optional<String> repo = WizardDefaults.repo(repoField.getText());
        if (repo.isEmpty()) {
            wizard.fail("Enter the repository as owner/name, for example tano/shop.");
            return;
        }
        try {
            WizardState state = wizard.state();
            List<co.tano.tanoops.model.Environment> envs = state.environments();
            AppConfig app = new AppConfig(nameField.getText().strip(), repo.get(), healthField.getText().strip(), envs);
            if (state.app != null && !state.app.repo().equals(app.repo())) {
                state.envExample = null; // another repository: read its .env.example again
            }
            state.app = app;
        } catch (IllegalArgumentException e) {
            wizard.fail(e.getMessage());
            return;
        }
        proceed.run();
    }
}
