package co.tano.tanoops.ui.dashboard;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.deploy.Diagnosis;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.service.HealthService;
import co.tano.tanoops.ssh.HostKeyException;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.Format;
import co.tano.tanoops.ui.common.HostKeyDialog;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.Duration;

/**
 * App cards with server and environment health; the health check on sign-in; New app,
 * Add existing app (one a teammate set up) and Settings.
 *
 * <p>Shows the newest known status at once, then checks every server again (all at the
 * same time) on opening and every minute while the screen is open.
 */
public class DashboardController {

    static final Duration REFRESH = Duration.minutes(1);

    private static final String NO_APPS = "No apps yet. New app sets up a fresh GoDaddy VPS and deploys test, "
            + "staging and production from GitHub. Add existing app adds one a teammate already set up.";

    /** The health report shows after each check until it is hidden; hidden stays hidden until TanoOps restarts. */
    private static final AtomicBoolean REPORT_DISMISSED = new AtomicBoolean();

    private final AppContext context;
    private final Navigator navigator;
    private final Timeline timer = new Timeline(new KeyFrame(REFRESH, e -> refresh()));
    private List<LocalRegistry.Entry> apps = List.of();
    private boolean checking;

    @FXML private Label message;
    @FXML private Label checkedAt;
    @FXML private Button refreshButton;
    @FXML private Button addExistingButton;
    @FXML private FlowPane cards;
    @FXML private VBox report;
    @FXML private VBox reportItems;
    @FXML private Label reportSummary;

    public DashboardController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        report.setVisible(false);
        report.setManaged(false);
        message.setText("Loading…");
        timer.setCycleCount(Timeline.INDEFINITE);
        // Stop checking once another screen replaces this one.
        cards.sceneProperty().addListener((obs, old, scene) -> {
            if (scene == null) {
                timer.stop();
            }
        });
        context.executor().run(() -> context.apps().apps(), this::show,
                error -> message.setText("Could not read the app list: " + Errors.describe(error)));
    }

    private void show(List<LocalRegistry.Entry> list) {
        apps = list;
        if (apps.isEmpty()) {
            cards.getChildren().clear();
            refreshButton.setDisable(true);
            message.setText(NO_APPS);
            return;
        }
        message.setText("");
        List<HealthService.Checked> known = new ArrayList<>();
        for (LocalRegistry.Entry entry : apps) {
            known.add(context.health().latest(entry.app().name()).orElse(null));
        }
        draw(known);
        refresh();
        timer.play();
    }

    private void draw(List<HealthService.Checked> checked) {
        Instant now = Instant.now();
        cards.getChildren().clear();
        for (int i = 0; i < apps.size(); i++) {
            LocalRegistry.Entry entry = apps.get(i);
            cards.getChildren().add(AppCard.of(entry, checked.get(i), now,
                    () -> navigator.show(Navigator.Screen.APP_DETAIL, entry.app().name())));
        }
    }

    @FXML
    private void refresh() {
        if (checking || apps.isEmpty()) {
            return;
        }
        checking = true;
        refreshButton.setDisable(true);
        checkedAt.setText("Checking " + apps.size() + (apps.size() == 1 ? " server…" : " servers…"));
        List<LocalRegistry.Entry> list = apps;
        context.executor().run(() -> context.health().checkAll(list), results -> {
            checking = false;
            refreshButton.setDisable(false);
            if (list != apps) {
                return;
            }
            draw(results);
            checkedAt.setText("Checked " + Format.time(Instant.now()));
            showReport(results);
        }, error -> {
            checking = false;
            refreshButton.setDisable(false);
            checkedAt.setText("Check failed: " + Errors.describe(error));
        });
    }

    /** What needs attention on every server, problems first. */
    private void showReport(List<HealthService.Checked> results) {
        if (REPORT_DISMISSED.get()) {
            return;
        }
        reportItems.getChildren().clear();
        int problems = 0;
        int warnings = 0;
        for (HealthService.Checked c : results) {
            String app = c.entry().app().name();
            if (!c.online()) {
                problems++;
                reportItems.getChildren().add(line(app, HealthReport.Level.PROBLEM,
                        "Server " + c.entry().server().host() + " cannot be reached: " + Errors.describe(c.error())));
                continue;
            }
            for (HealthReport.Item item : c.report().attention()) {
                if (item.level() == HealthReport.Level.PROBLEM) {
                    problems++;
                } else {
                    warnings++;
                }
                reportItems.getChildren().add(line(app, item.level(), item.detail()));
            }
        }
        reportSummary.setText(problems + warnings == 0
                ? "All " + results.size() + (results.size() == 1 ? " server is" : " servers are") + " healthy."
                : count(problems, "problem") + ", " + count(warnings, "warning") + ".");
        report.setVisible(true);
        report.setManaged(true);
    }

    private static HBox line(String app, HealthReport.Level level, String text) {
        Label symbol = new Label(Diagnosis.symbol(level));
        symbol.getStyleClass().addAll("check-symbol", Format.styleOf(level));
        Label appName = new Label(app);
        appName.getStyleClass().add("section-title");
        Label detail = new Label(text);
        detail.setWrapText(true);
        return new HBox(8, symbol, appName, detail);
    }

    private static String count(int n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    @FXML
    private void hideReport() {
        REPORT_DISMISSED.set(true);
        report.setVisible(false);
        report.setManaged(false);
    }

    @FXML
    private void addExisting() {
        AddExistingDialog.show(window()).ifPresent(this::addFrom);
    }

    /** Reads the app from the server; a new server's fingerprint is confirmed first. */
    private void addFrom(ServerInfo server) {
        addExistingButton.setDisable(true);
        message.setText("Connecting to " + server.host() + "…");
        context.executor().run(() -> context.apps().addExisting(server, context.hostKeys()), entry -> {
            addExistingButton.setDisable(false);
            String name = entry.app().name();
            context.executor().run(() -> context.apps().apps(), list -> {
                show(list);
                message.setText("Added " + name + " from " + server.host() + ".");
            }, error -> message.setText("Added " + name + ", but the list could not be read: "
                    + Errors.describe(error)));
        }, error -> {
            addExistingButton.setDisable(false);
            if (error instanceof HostKeyException e && e.status() == HostKeyStore.Status.UNKNOWN) {
                if (HostKeyDialog.confirmNew(window(), e)) {
                    context.servers().trust(server, e.presentedFingerprint());
                    addFrom(server);
                } else {
                    message.setText("Not added: the fingerprint was not confirmed.");
                }
                return;
            }
            if (error instanceof HostKeyException e) {
                HostKeyDialog.showChanged(window(), e);
                message.setText("Not added: the server's key changed.");
                return;
            }
            message.setText(apps.isEmpty() ? NO_APPS : "");
            ConfirmDialog.error(window(), "Could not add the app", Errors.describe(error));
        });
    }

    @FXML
    private void settings() {
        timer.stop();
        navigator.show(Navigator.Screen.SETTINGS);
    }

    private Window window() {
        return cards.getScene().getWindow();
    }

    @FXML
    private void newApp() {
        timer.stop();
        navigator.show(Navigator.Screen.WIZARD);
    }
}
