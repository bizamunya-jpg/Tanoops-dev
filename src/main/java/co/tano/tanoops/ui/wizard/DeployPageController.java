package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.service.DeployService;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ui.common.Errors;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * Wizard page: First deploy of each environment.
 *
 * <p>Installs the TanoOps tools and the server's read-only GitHub key once, then deploys
 * the environments one by one. A failure stops there; Retry continues with the
 * environments not yet live.
 */
public class DeployPageController implements WizardPage {

    @FXML private VBox rows;
    @FXML private VBox keyPane;
    @FXML private Label keyHelp;
    @FXML private TextField keyField;
    @FXML private Hyperlink keyLink;
    @FXML private Button deployButton;

    private final Map<String, Label[]> rowLabels = new LinkedHashMap<>();
    private Wizard wizard;
    private String keyPage;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
        showKeyPane(false);
    }

    @Override
    public void shown() {
        WizardState state = wizard.state();
        rows.getChildren().clear();
        rowLabels.clear();
        for (Environment env : state.environments()) {
            Label symbol = new Label();
            symbol.getStyleClass().add("check-symbol");
            Label name = new Label(env.name() + "  (" + env.branch() + " → " + env.frontendDomain() + ")");
            name.setMinWidth(320);
            Label message = new Label();
            message.setWrapText(true);
            rowLabels.put(env.name(), new Label[] {symbol, message});
            rows.getChildren().add(new HBox(10, symbol, name, message));
            DeployRecord done = state.deployed.get(env.name());
            if (done != null) {
                mark(env.name(), "✓", "check-ok", "live: " + done.shortCommit());
            } else {
                mark(env.name(), "○", "check-todo", "");
            }
        }
        boolean all = allDeployed();
        deployButton.setDisable(all);
        deployButton.setText(state.deployed.isEmpty() ? "Start deploy" : "Continue deploy");
        wizard.canNext(all);
    }

    private boolean allDeployed() {
        WizardState state = wizard.state();
        return state.environments().stream().allMatch(e -> state.deployed.containsKey(e.name()));
    }

    @FXML
    private void deploy() {
        WizardState state = wizard.state();
        AppConfig app = state.app;
        DeployService deploys = wizard.context().deploys();
        List<Environment> todo = state.environments().stream()
                .filter(e -> !state.deployed.containsKey(e.name())).toList();
        // Copies for the background thread; the values never leave memory except to the server.
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        todo.forEach(e -> values.put(e.name(), new LinkedHashMap<>(state.values.getOrDefault(e.name(), Map.of()))));
        boolean toolsReady = state.toolsReady;
        boolean keyByHand = state.keyAddedByHand;
        String host = state.server.host();

        deployButton.setDisable(true);
        showKeyPane(false);
        wizard.run("Deploying…", () -> {
            SshConnection connection = state.keyConnection(wizard.context().servers());
            if (!toolsReady) {
                deploys.prepareServer(connection, app, host, keyByHand, wizard::log);
                Platform.runLater(() -> state.toolsReady = true);
            }
            for (Environment env : todo) {
                Platform.runLater(() -> mark(env.name(), "●", "check-running", "deploying…"));
                try {
                    DeployRecord record = deploys.deploy(connection, app, env, values.get(env.name()), wizard::log);
                    Platform.runLater(() -> {
                        state.deployed.put(env.name(), record);
                        mark(env.name(), "✓", "check-ok", "live: " + record.shortCommit());
                    });
                } catch (Exception e) {
                    Platform.runLater(() -> mark(env.name(), "✗", "check-fail", Errors.describe(e)));
                    throw e;
                }
            }
            return null;
        }, done -> shown(), error -> {
            deployButton.setDisable(false);
            if (error instanceof DeployService.DeployKeyNeededException need) {
                askForKey(need);
                wizard.status("Waiting for the deploy key to be added on GitHub.");
            } else {
                wizard.fail(Errors.describe(error));
                wizard.retry(this::deploy);
            }
        });
    }

    private void askForKey(DeployService.DeployKeyNeededException need) {
        keyField.setText(need.publicKeyLine());
        keyPage = need.settingsUrl();
        keyHelp.setText("TanoOps is not signed in to GitHub, so add this key yourself: on the repository's "
                + "Deploy keys page, choose Add deploy key, paste it, and leave \"Allow write access\" off.");
        showKeyPane(true);
    }

    @FXML
    private void copyKey() {
        ClipboardContent content = new ClipboardContent();
        content.putString(keyField.getText());
        Clipboard.getSystemClipboard().setContent(content);
    }

    @FXML
    private void openKeyPage() {
        if (keyPage != null) {
            wizard.context().hostServices().showDocument(keyPage);
        }
    }

    @FXML
    private void keyAdded() {
        wizard.state().keyAddedByHand = true;
        showKeyPane(false);
        deploy();
    }

    private void showKeyPane(boolean show) {
        keyPane.setVisible(show);
        keyPane.setManaged(show);
        deployButton.setVisible(!show); // "I added it, continue" takes its place
        deployButton.setManaged(!show);
    }

    private void mark(String env, String symbol, String style, String message) {
        Label[] labels = rowLabels.get(env);
        if (labels == null) {
            return;
        }
        labels[0].setText(symbol);
        labels[0].getStyleClass().removeIf(s -> s.startsWith("check-") && !s.equals("check-symbol"));
        labels[0].getStyleClass().add(style);
        labels[1].setText(message);
    }
}
