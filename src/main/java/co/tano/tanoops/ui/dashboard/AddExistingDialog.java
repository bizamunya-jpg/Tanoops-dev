package co.tano.tanoops.ui.dashboard;

import co.tano.tanoops.model.ServerInfo;
import java.util.Optional;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** Asks for the server of an app someone else set up: address and SSH port. */
final class AddExistingDialog {

    private AddExistingDialog() {
    }

    /** The server to read the app from, or empty if cancelled. */
    static Optional<ServerInfo> show(Window owner) {
        TextField host = new TextField();
        host.setPromptText("203.0.113.10");
        TextField port = new TextField("22");
        port.setPrefColumnCount(5);
        Label problem = new Label();
        problem.getStyleClass().add("error");
        Label help = new Label("For an app a teammate already set up with TanoOps. First copy your public key "
                + "(Settings → Your public key) and ask them to add it under the app → Team access. TanoOps then "
                + "reads the app's configuration from the server; no secrets are copied to this computer.");
        help.setWrapText(true);
        help.setMaxWidth(460);
        help.getStyleClass().add("muted");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.addRow(0, new Label("Server IP or name"), host);
        grid.addRow(1, new Label("SSH port"), port);

        ButtonType add = new ButtonType("Connect and add", ButtonBar.ButtonData.OK_DONE);
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("Add existing app");
        dialog.setHeaderText("Add an app that is already set up");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, add);
        dialog.getDialogPane().setContent(new VBox(12, help, grid, problem));

        Runnable check = () -> {
            String p = problemWith(host.getText(), port.getText());
            problem.setText(p == null || host.getText().isBlank() ? "" : p);
            dialog.getDialogPane().lookupButton(add).setDisable(p != null);
        };
        host.textProperty().addListener((o, a, b) -> check.run());
        port.textProperty().addListener((o, a, b) -> check.run());
        check.run();
        host.requestFocus();
        if (dialog.showAndWait().filter(add::equals).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(server(host.getText(), port.getText()));
    }

    /** Why the address cannot be used, or null. */
    static String problemWith(String host, String port) {
        try {
            server(host, port);
            return null;
        } catch (NumberFormatException e) {
            return "The SSH port must be a number.";
        } catch (IllegalArgumentException | NullPointerException e) {
            return e.getMessage();
        }
    }

    private static ServerInfo server(String host, String port) {
        return new ServerInfo(host.strip(), Integer.parseInt(port.strip()), null, false);
    }
}
