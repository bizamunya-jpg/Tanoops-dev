package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.deploy.EnvironmentUpdate;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import co.tano.tanoops.ui.common.Format;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.event.ActionEvent;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Change one environment's branch, domains or ports. Checked as the app would be saved
 * (valid names, no port used twice) before the dialog closes.
 */
final class SettingsDialog {

    private SettingsDialog() {
    }

    /** The changed environment, or empty if cancelled or nothing changed. */
    static Optional<Environment> show(Window owner, AppConfig app, Environment env) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("Change settings");
        dialog.setHeaderText(app.name() + " · " + Format.envName(env.name()) + ": branch, domains and ports");
        ButtonType apply = new ButtonType("Apply and restart", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, apply);

        TextField branch = field(env.branch());
        TextField frontend = field(env.frontendDomain());
        TextField backend = field(env.backendDomain());
        TextField frontPort = field(Integer.toString(env.ports().frontend()));
        TextField backPort = field(Integer.toString(env.ports().backend()));
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.addRow(0, new Label("Branch"), branch);
        grid.addRow(1, new Label("Frontend domain"), frontend);
        grid.addRow(2, new Label("Backend domain"), backend);
        grid.addRow(3, new Label("Frontend port"), frontPort);
        grid.addRow(4, new Label("Backend port"), backPort);

        Label note = new Label("A new branch is deployed at once. New domains need their DNS pointing at the "
                + "server; HTTPS is set up again for them. Only " + Format.envName(env.name()) + " restarts.");
        note.setWrapText(true);
        note.getStyleClass().add("muted");
        Label error = new Label();
        error.getStyleClass().add("error");
        error.setWrapText(true);
        VBox content = new VBox(12, note, grid, error);
        content.setPrefWidth(520);
        dialog.getDialogPane().setContent(content);

        Environment[] result = new Environment[1];
        dialog.getDialogPane().lookupButton(apply).addEventFilter(ActionEvent.ACTION, e -> {
            try {
                Environment changed = new Environment(env.name(), branch.getText().strip(),
                        frontend.getText().strip(), backend.getText().strip(),
                        new Ports(port(frontPort, "Frontend port"), port(backPort, "Backend port")));
                List<Environment> envs = new ArrayList<>();
                for (Environment other : app.environments()) {
                    envs.add(other.name().equals(env.name()) ? changed : other);
                }
                new AppConfig(app.name(), app.repo(), app.healthPath(), envs); // ports used twice?
                if (!EnvironmentUpdate.Change.between(env, changed).any()) {
                    throw new IllegalArgumentException("Nothing was changed.");
                }
                result[0] = changed;
            } catch (IllegalArgumentException ex) {
                error.setText(ex.getMessage());
                e.consume();
            }
        });
        return dialog.showAndWait().filter(apply::equals).map(b -> result[0]);
    }

    private static int port(TextField field, String what) {
        try {
            return Integer.parseInt(field.getText().strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a number.");
        }
    }

    private static TextField field(String text) {
        TextField field = new TextField(text);
        field.setPrefColumnCount(28);
        return field;
    }
}
