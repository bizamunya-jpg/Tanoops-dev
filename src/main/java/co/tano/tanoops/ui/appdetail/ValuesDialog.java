package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.deploy.EnvFile;
import co.tano.tanoops.service.AppService;
import co.tano.tanoops.ui.common.Format;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * The edit form for one environment's {@code .env}: hidden values (show on request),
 * missing ones marked, extra variables can be added. Values live only in this dialog.
 */
final class ValuesDialog {

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** One variable: a hidden and a visible field sharing the same text. */
    private record Field(String name, PasswordField hidden, TextField shown) {
        String value() {
            return shown.getText();
        }
    }

    private ValuesDialog() {
    }

    /** The new values, or empty if the person cancelled. */
    static Optional<Map<String, String>> show(Window owner, String app, String envName, AppService.Values values) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("Edit values");
        dialog.setHeaderText(app + " · " + Format.envName(envName) + ": .env values");
        ButtonType save = new ButtonType("Save and restart " + Format.envName(envName), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, save);

        BooleanProperty reveal = new SimpleBooleanProperty(false);
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(6);
        Map<String, Field> fields = new LinkedHashMap<>();
        List<String> missing = values.missing();
        for (String name : values.names()) {
            addRow(grid, fields, name, values.values().getOrDefault(name, ""), missing.contains(name), reveal);
        }

        TextField newName = new TextField();
        newName.setPromptText("NEW_VARIABLE");
        Button add = new Button("Add");
        Label addError = new Label();
        addError.getStyleClass().add("error");
        add.setOnAction(e -> {
            String name = newName.getText().strip();
            if (!NAME.matcher(name).matches()) {
                addError.setText("Letters, digits and _ only, not starting with a digit.");
            } else if (fields.containsKey(name) || EnvFile.RESERVED.contains(name)) {
                addError.setText(EnvFile.RESERVED.contains(name) ? name + " is set by TanoOps." : name + " is already there.");
            } else {
                addError.setText("");
                addRow(grid, fields, name, "", false, reveal);
                newName.clear();
            }
        });

        CheckBox showValues = new CheckBox("Show values");
        reveal.bind(showValues.selectedProperty());
        Label note = new Label((values.exampleRead() ? "Names come from the repository's .env.example. " :
                "The repository's .env.example could not be read; these are the names in the server's .env. ")
                + "TanoOps sets " + String.join(", ", EnvFile.RESERVED) + " itself. Values go to the server "
                + "only and are never saved on this computer.");
        note.setWrapText(true);
        note.getStyleClass().add("muted");
        Label missingNote = new Label(missing.isEmpty() ? "" : "Empty: " + String.join(", ", missing));
        missingNote.getStyleClass().add("check-warn");

        ScrollPane scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.min(420, 34 * Math.max(3, fields.size())));
        VBox content = new VBox(10, note, showValues, scroll, missingNote,
                new HBox(8, newName, add), addError);
        content.setPrefWidth(620);
        dialog.getDialogPane().setContent(content);

        Node saveButton = dialog.getDialogPane().lookupButton(save);
        saveButton.addEventFilter(ActionEvent.ACTION, e -> {
            if (fields.isEmpty()) {
                addError.setText("There are no values to save.");
                e.consume();
            }
        });
        return dialog.showAndWait().filter(save::equals).map(b -> {
            Map<String, String> result = new LinkedHashMap<>(values.values());
            fields.forEach((name, field) -> result.put(name, field.value()));
            return result;
        });
    }

    private static void addRow(GridPane grid, Map<String, Field> fields, String name, String value, boolean missing,
            BooleanProperty reveal) {
        Label label = new Label(name);
        label.getStyleClass().add("mono");
        if (missing) {
            label.getStyleClass().add("check-warn");
        }
        PasswordField hidden = new PasswordField();
        TextField shown = new TextField();
        hidden.textProperty().bindBidirectional(shown.textProperty());
        shown.setText(value);
        hidden.visibleProperty().bind(reveal.not());
        shown.visibleProperty().bind(reveal);
        hidden.setPrefColumnCount(32);
        shown.setPrefColumnCount(32);
        StackPane cell = new StackPane(hidden, shown);
        grid.addRow(fields.size(), label, cell);
        fields.put(name, new Field(name, hidden, shown));
    }
}
