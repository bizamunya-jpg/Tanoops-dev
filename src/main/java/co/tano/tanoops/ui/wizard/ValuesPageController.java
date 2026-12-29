package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.deploy.EnvFile;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.service.AppService;
import co.tano.tanoops.service.DeployService;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Wizard page: One .env form per environment, built from .env.example.
 *
 * <p>Values live only in {@link WizardState#values} until the deploy uploads them.
 * TanoOps's own variables (ports, domains…) are not asked for; they are added.
 */
public class ValuesPageController implements WizardPage {

    @FXML private Label sourceLabel;
    @FXML private Button loadButton;
    @FXML private Hyperlink pasteLink;
    @FXML private VBox pastePane;
    @FXML private TextArea pasteArea;
    @FXML private TabPane tabs;

    /** Environment → variable → its field. */
    private final Map<String, Map<String, TextField>> fields = new LinkedHashMap<>();
    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
        showPaste(false);
    }

    @Override
    public void shown() {
        WizardState state = wizard.state();
        rebuild();
        if (state.envExample == null) {
            loadFromGitHub();
        } else {
            sourceLabel.setText(EnvFile.names(state.envExample).size() + " variables from .env.example");
        }
    }

    @FXML
    private void loadFromGitHub() {
        WizardState state = wizard.state();
        AppService apps = wizard.context().apps();
        String repo = state.app.repo();
        loadButton.setDisable(true);
        wizard.run("Reading .env.example from " + repo + "…", () -> apps.envExample(repo), example -> {
            loadButton.setDisable(false);
            if (example.isPresent()) {
                use(example.get(), ".env.example from " + repo);
            } else {
                sourceLabel.setText(repo + " has no .env.example. Paste the variables, or continue without any.");
                showPaste(true);
            }
        }, error -> {
            loadButton.setDisable(false);
            if (error instanceof DeployService.NotSignedInException) {
                sourceLabel.setText("Not signed in to GitHub: paste the repository's .env.example.");
                loadButton.setDisable(true);
            } else {
                sourceLabel.setText(Errors.describe(error));
            }
            showPaste(true);
        });
    }

    @FXML
    private void togglePaste() {
        showPaste(!pastePane.isVisible());
    }

    @FXML
    private void usePasted() {
        String text = pasteArea.getText();
        if (EnvFile.parse(text).isEmpty()) {
            wizard.fail("No KEY=value lines found in the pasted text.");
            return;
        }
        use(text, "pasted .env.example");
        showPaste(false);
    }

    private void use(String example, String source) {
        save();
        wizard.state().envExample = example;
        sourceLabel.setText(EnvFile.names(example).size() + " variables from " + source);
        rebuild();
    }

    private void showPaste(boolean show) {
        pastePane.setVisible(show);
        pastePane.setManaged(show);
        pasteLink.setText(show ? "Hide" : "Paste .env.example");
    }

    /** Builds one tab per environment from the example and the values typed so far. */
    private void rebuild() {
        save();
        WizardState state = wizard.state();
        String example = state.envExample == null ? "" : state.envExample;
        Map<String, String> exampleValues = EnvFile.parse(example);
        String selected = tabs.getSelectionModel().getSelectedItem() == null ? null
                : (String) tabs.getSelectionModel().getSelectedItem().getUserData();
        tabs.getTabs().clear();
        fields.clear();
        String first = null;
        for (Environment env : state.environments()) {
            Map<String, String> values = state.values.computeIfAbsent(env.name(), n -> new LinkedHashMap<>());
            List<String> names = EnvFile.formNames(example, values);
            Map<String, TextField> envFields = new LinkedHashMap<>();
            GridPane grid = new GridPane();
            grid.setHgap(12);
            grid.setVgap(8);
            ColumnConstraints valueColumn = new ColumnConstraints();
            valueColumn.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().addAll(new ColumnConstraints(), valueColumn);
            int row = 0;
            for (String name : names) {
                TextField field = WizardDefaults.looksSecret(name) ? new PasswordField() : new TextField();
                field.setText(values.getOrDefault(name, ""));
                String hint = exampleValues.getOrDefault(name, "");
                if (!hint.isBlank() && !WizardDefaults.looksSecret(name)) {
                    field.setPromptText("e.g. " + hint);
                }
                Label label = new Label(name);
                label.getStyleClass().add("mono");
                grid.add(label, 0, row);
                grid.add(field, 1, row);
                envFields.put(name, field);
                row++;
            }
            fields.put(env.name(), envFields);
            VBox content = new VBox(10);
            content.getStyleClass().add("tab-content");
            if (names.isEmpty()) {
                content.getChildren().add(new Label("No variables yet. TanoOps adds APP_NAME, APP_ENV, APP_DOMAIN, "
                        + "API_DOMAIN, FRONTEND_PORT, BACKEND_PORT and COMPOSE_PROJECT_NAME by itself."));
            } else {
                if (first != null) {
                    String from = first;
                    Button copy = new Button("Copy values from " + from);
                    copy.setOnAction(e -> copyValues(from, env.name()));
                    content.getChildren().add(copy);
                }
                content.getChildren().add(grid);
            }
            Tab tab = new Tab(env.name().equals("prod") ? "production" : env.name(), content);
            tab.setUserData(env.name());
            tabs.getTabs().add(tab);
            if (env.name().equals(selected)) {
                tabs.getSelectionModel().select(tab);
            }
            if (first == null) {
                first = env.name();
            }
        }
    }

    private void copyValues(String from, String to) {
        Map<String, TextField> source = fields.get(from);
        fields.get(to).forEach((name, field) -> {
            TextField other = source.get(name);
            if (other != null && field.getText().isEmpty()) {
                field.setText(other.getText());
            }
        });
    }

    /** Copies the fields into the state. */
    private void save() {
        WizardState state = wizard.state();
        fields.forEach((env, envFields) -> {
            Map<String, String> values = state.values.computeIfAbsent(env, n -> new LinkedHashMap<>());
            envFields.forEach((name, field) -> values.put(name, field.getText()));
        });
    }

    @Override
    public void next(Runnable proceed) {
        save();
        WizardState state = wizard.state();
        if (state.envExample == null && !ConfirmDialog.confirm(wizard.window(), "No .env.example",
                "TanoOps has no list of variables for this app, so each .env will hold only TanoOps's own values. "
                        + "You can add values later from the app's page.", "Continue")) {
            return;
        }
        List<String> missing = new ArrayList<>();
        for (Environment env : state.environments()) {
            Map<String, String> values = state.values.getOrDefault(env.name(), Map.of());
            List<String> names = EnvFile.formNames(Optional.ofNullable(state.envExample).orElse(""), values);
            for (String name : EnvFile.missing(names, values)) {
                missing.add(env.name() + ": " + name);
            }
        }
        if (!missing.isEmpty() && !ConfirmDialog.confirm(wizard.window(), missing.size() + " empty values",
                "These are empty and will be written as empty:\n" + String.join("\n", missing.subList(0,
                        Math.min(12, missing.size()))) + (missing.size() > 12 ? "\n…" : ""), "Continue anyway")) {
            return;
        }
        proceed.run();
    }
}
