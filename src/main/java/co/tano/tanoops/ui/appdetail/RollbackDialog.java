package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.ui.common.Format;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Choose a recent healthy deploy to return to.
 */
final class RollbackDialog {

    private RollbackDialog() {
    }

    static Optional<DeployRecord> show(Window owner, String app, String envName, List<DeployRecord> choices) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("Roll back");
        dialog.setHeaderText(app + " · " + Format.envName(envName) + ": return to an earlier version");
        ButtonType next = new ButtonType("Roll back", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, next);

        Instant now = Instant.now();
        ListView<DeployRecord> list = new ListView<>();
        list.getItems().setAll(choices);
        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(DeployRecord r, boolean empty) {
                super.updateItem(r, empty);
                setText(empty || r == null ? null : r.shortCommit() + "   " + Format.time(r.time()) + " ("
                        + Format.ago(r.time(), now) + ")");
            }
        });
        list.setPrefHeight(260);
        if (!choices.isEmpty()) {
            list.getSelectionModel().selectFirst();
        }
        Label note = new Label("These versions were live and healthy before. The one you choose is built and "
                + "health-checked; if it is not healthy, the current version stays. The next push to the branch "
                + "deploys as usual.");
        note.setWrapText(true);
        note.getStyleClass().add("muted");
        VBox content = new VBox(10, note, list);
        content.setPrefWidth(480);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().lookupButton(next).disableProperty()
                .bind(list.getSelectionModel().selectedItemProperty().isNull());
        return dialog.showAndWait().filter(next::equals).map(b -> list.getSelectionModel().getSelectedItem());
    }
}
