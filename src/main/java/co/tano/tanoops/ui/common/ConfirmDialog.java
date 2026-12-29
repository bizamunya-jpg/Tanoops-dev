package co.tano.tanoops.ui.common;

import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Confirmation for risky actions; production requires typing the app name.
 */
public final class ConfirmDialog {

    private ConfirmDialog() {
    }

    /** Yes / Cancel. */
    public static boolean confirm(Window owner, String title, String message, String action) {
        ButtonType yes = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, null, ButtonType.CANCEL, yes);
        alert.initOwner(owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.getDialogPane().setContent(wrapped(message));
        return alert.showAndWait().filter(yes::equals).isPresent();
    }

    /** The action button stays disabled until {@code required} is typed exactly. */
    public static boolean confirmTyped(Window owner, String title, String message, String action, String required) {
        ButtonType yes = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.WARNING, null, ButtonType.CANCEL, yes);
        alert.initOwner(owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        TextField typed = new TextField();
        typed.setPromptText(required);
        alert.getDialogPane().setContent(new VBox(10, wrapped(message),
                wrapped("Type " + required + " to confirm:"), typed));
        Node button = alert.getDialogPane().lookupButton(yes);
        button.setDisable(true);
        typed.textProperty().addListener((o, a, text) -> button.setDisable(!matches(required, text)));
        typed.requestFocus();
        return alert.showAndWait().filter(yes::equals).isPresent() && matches(required, typed.getText());
    }

    /** Exact match, ignoring spaces around. */
    public static boolean matches(String required, String typed) {
        return typed != null && typed.strip().equals(required);
    }

    public static void error(Window owner, String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, null, ButtonType.OK);
        alert.initOwner(owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.getDialogPane().setContent(wrapped(message));
        alert.showAndWait();
    }

    private static Label wrapped(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(480);
        return label;
    }
}
