package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.Environment;
import co.tano.tanoops.ui.common.Errors;
import javafx.fxml.FXML;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * Wizard page: The app is set up and appears on the dashboard.
 *
 * <p>Saves the app (configuration and server, never values) to this laptop's list.
 */
public class DonePageController implements WizardPage {

    @FXML private Label headline;
    @FXML private VBox links;
    @FXML private Label saved;

    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
    }

    @Override
    public void shown() {
        WizardState state = wizard.state();
        headline.setText(state.app.name() + " is live");
        links.getChildren().clear();
        for (Environment env : state.environments()) {
            String scheme = state.httpsDone.contains(env.name()) ? "https://" : "http://";
            String url = scheme + env.frontendDomain();
            Hyperlink link = new Hyperlink(url);
            link.setOnAction(e -> wizard.context().hostServices().showDocument(url));
            Label name = new Label(env.name().equals("prod") ? "production" : env.name());
            name.setMinWidth(100);
            links.getChildren().add(new HBox(8, name, link));
        }
        if (!state.saved) {
            save();
        }
    }

    private void save() {
        WizardState state = wizard.state();
        wizard.canNext(false);
        wizard.run("Saving…", () -> wizard.context().apps().save(state.app, state.server), entry -> {
            state.saved = true;
            saved.setText("Saved to this laptop's app list. Press Finish to see it on the dashboard.");
            wizard.canNext(true);
        }, error -> {
            wizard.fail("The app is set up, but saving it on this laptop failed: " + Errors.describe(error));
            wizard.retry(this::save);
            wizard.canNext(true);
        });
    }
}
