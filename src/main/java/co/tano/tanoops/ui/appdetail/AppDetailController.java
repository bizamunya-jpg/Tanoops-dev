package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.service.HealthService;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.Format;
import co.tano.tanoops.ui.diagnosis.DiagnosisController;
import co.tano.tanoops.ui.logs.LogsController;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;

/**
 * One app: three environment panels with status, recent deploys and actions.
 *
 * <p>Opened with the app's name. Work goes through services, never SSH from here.
 */
public class AppDetailController implements Navigator.Opens<String> {

    private final AppContext context;
    private final Navigator navigator;
    private final List<EnvironmentPanel> panels = new ArrayList<>();
    private LocalRegistry.Entry entry;

    @FXML private Label title;
    @FXML private Label subtitle;
    @FXML private Label server;
    @FXML private Label message;
    @FXML private Button refreshButton;
    @FXML private HBox environments;

    public AppDetailController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        title.setText("App");
        refreshButton.setDisable(true);
    }

    @Override
    public void open(String appName) {
        title.setText(appName);
        message.setText("Loading…");
        context.executor().run(() -> context.apps().app(appName)
                .orElseThrow(() -> new IOException(appName + " is not on this computer any more.")),
                this::show, error -> message.setText(Errors.describe(error)));
    }

    private void show(LocalRegistry.Entry e) {
        entry = e;
        subtitle.setText(e.app().repo() + " · health path " + e.app().healthPath());
        server.setText("Server " + e.server().host());
        panels.clear();
        environments.getChildren().clear();
        for (Environment env : e.app().environments()) {
            EnvironmentPanel panel = new EnvironmentPanel(env,
                    () -> navigator.show(Navigator.Screen.LOGS,
                            new LogsController.Target(e.app().name(), env.name())),
                    () -> navigator.show(Navigator.Screen.DIAGNOSIS,
                            new DiagnosisController.Target(e.app().name(), env.name())));
            panels.add(panel);
            environments.getChildren().add(panel.view());
        }
        context.health().latest(e.app().name()).ifPresent(this::showStatus);
        refresh();
    }

    @FXML
    private void refresh() {
        if (entry == null) {
            return;
        }
        LocalRegistry.Entry e = entry;
        refreshButton.setDisable(true);
        message.setText("Checking the server…");
        context.executor().run(() -> context.health().check(e), checked -> {
            refreshButton.setDisable(false);
            showStatus(checked);
            message.setText(checked.online() ? "Checked " + Format.time(Instant.now()) : "");
        }, error -> {
            refreshButton.setDisable(false);
            message.setText(Errors.describe(error));
        });
        context.executor().run(() -> context.health().recentDeploys(e), this::showDeploys, error -> {
            for (EnvironmentPanel p : panels) {
                p.deploysFailed("Could not read the deploys: " + Errors.describe(error));
            }
        });
    }

    private void showStatus(HealthService.Checked checked) {
        if (checked.online()) {
            var r = checked.report();
            server.setText("Server " + entry.server().host() + " · " + Format.machine(r.machine())
                    + (r.machine().uptimeSeconds() >= 0 ? " · up " + Format.uptime(r.machine().uptimeSeconds()) : ""));
            server.getStyleClass().remove("error");
            for (EnvironmentPanel p : panels) {
                p.update(r.environment(p.environment().name()));
            }
        } else {
            server.setText("Server " + entry.server().host() + " cannot be reached: "
                    + Errors.describe(checked.error()));
            if (!server.getStyleClass().contains("error")) {
                server.getStyleClass().add("error");
            }
            for (EnvironmentPanel p : panels) {
                p.update(null);
            }
        }
    }

    private void showDeploys(Map<String, List<DeployRecord>> byEnv) {
        Instant now = Instant.now();
        for (EnvironmentPanel p : panels) {
            p.deploys(byEnv.getOrDefault(p.environment().name(), List.of()), now);
        }
    }

    @FXML
    private void diagnose() {
        if (entry != null) {
            navigator.show(Navigator.Screen.DIAGNOSIS, new DiagnosisController.Target(entry.app().name(), null));
        }
    }

    @FXML
    private void back() {
        navigator.show(Navigator.Screen.DASHBOARD);
    }
}
