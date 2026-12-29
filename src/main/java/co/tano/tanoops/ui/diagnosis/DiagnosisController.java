package co.tano.tanoops.ui.diagnosis;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.deploy.Diagnosis;
import co.tano.tanoops.deploy.Diagnosis.Finding;
import co.tano.tanoops.model.HealthReport.Level;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.Format;
import java.io.IOException;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * Step-by-step "why is it down?" findings and the suggested fix.
 *
 * <p>Opened with an app and an environment (or null for all of them). Findings appear as
 * they are found; the first problem is shown as the likely cause.
 */
public class DiagnosisController implements Navigator.Opens<DiagnosisController.Target> {

    /** What to diagnose: one environment, or all when {@code env} is null. */
    public record Target(String app, String env) {
    }

    private final AppContext context;
    private final Navigator navigator;
    private LocalRegistry.Entry entry;
    private Target target;
    private Diagnosis.Report last;
    private boolean running;

    @FXML private Label title;
    @FXML private Label status;
    @FXML private ProgressIndicator spinner;
    @FXML private VBox cause;
    @FXML private Label causeText;
    @FXML private Label causeFix;
    @FXML private VBox findings;
    @FXML private Button againButton;
    @FXML private Button copyButton;

    public DiagnosisController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        show(cause, false);
        spinner.setVisible(false);
        againButton.setDisable(true);
        copyButton.setDisable(true);
    }

    @Override
    public void open(Target t) {
        target = t;
        title.setText("Why is it down? · " + t.app() + (t.env() == null ? "" : " · " + Format.envName(t.env())));
        status.setText("Loading…");
        context.executor().run(() -> context.apps().app(t.app())
                .orElseThrow(() -> new IOException(t.app() + " is not on this computer any more.")), e -> {
                    entry = e;
                    run();
                }, error -> status.setText(Errors.describe(error)));
    }

    @FXML
    private void run() {
        if (entry == null || running) {
            return;
        }
        running = true;
        findings.getChildren().clear();
        show(cause, false);
        spinner.setVisible(true);
        againButton.setDisable(true);
        copyButton.setDisable(true);
        status.setText("Checking DNS, the network, the login and the server…");
        LocalRegistry.Entry e = entry;
        context.executor().run(() -> context.diagnosis().diagnose(e, target.env(),
                f -> Platform.runLater(() -> findings.getChildren().add(row(f)))), this::done, error -> {
                    finish();
                    status.setText("The diagnosis stopped: " + Errors.describe(error));
                });
    }

    private void done(Diagnosis.Report report) {
        finish();
        last = report;
        copyButton.setDisable(false);
        long problems = report.withLevel(Level.PROBLEM).size();
        long warnings = report.withLevel(Level.WARNING).size();
        status.setText("Done: " + report.findings().size() + " checks, " + problems + " problems, " + warnings
                + " warnings.");
        report.cause().ifPresentOrElse(c -> {
            causeText.setText("Likely cause: " + c.message());
            causeFix.setText(c.fix());
            cause.getStyleClass().setAll("notice");
        }, () -> {
            causeText.setText("No problem found.");
            causeFix.setText(warnings > 0 ? "Have a look at the warnings below." : "Everything that TanoOps can "
                    + "check answers as it should. If people still cannot reach the site, check their address "
                    + "and try from another network.");
            cause.getStyleClass().setAll("ok-box");
        });
        show(cause, true);
    }

    private void finish() {
        running = false;
        spinner.setVisible(false);
        againButton.setDisable(false);
    }

    private static VBox row(Finding f) {
        Label symbol = new Label(Diagnosis.symbol(f.level()));
        symbol.getStyleClass().addAll("check-symbol", Format.styleOf(f.level()));
        Label area = new Label(f.area().label());
        area.getStyleClass().add("section-title");
        area.setMinWidth(110);
        Label message = new Label(f.message());
        message.setWrapText(true);
        VBox box = new VBox(4, new HBox(8, symbol, area, message));
        if (!f.fix().isEmpty()) {
            Label fix = new Label("→ " + f.fix());
            fix.setWrapText(true);
            fix.getStyleClass().add("muted");
            fix.setPadding(new Insets(0, 0, 0, 26));
            box.getChildren().add(fix);
        }
        if (!f.evidence().isEmpty()) {
            TextArea lines = new TextArea(String.join("\n", f.evidence()));
            lines.setEditable(false);
            lines.getStyleClass().add("log-area");
            lines.setPrefRowCount(Math.min(12, f.evidence().size()));
            TitledPane evidence = new TitledPane("Show " + f.evidence().size()
                    + (f.evidence().size() == 1 ? " line" : " lines"), lines);
            evidence.setExpanded(f.level() == Level.PROBLEM);
            evidence.setAnimated(false);
            VBox.setMargin(evidence, new Insets(0, 0, 0, 26));
            box.getChildren().add(evidence);
        }
        box.getStyleClass().add("finding");
        return box;
    }

    @FXML
    private void copy() {
        if (last != null) {
            ClipboardContent content = new ClipboardContent();
            content.putString(last.text());
            Clipboard.getSystemClipboard().setContent(content);
            status.setText("Copied the findings.");
        }
    }

    @FXML
    private void back() {
        if (target != null) {
            navigator.show(Navigator.Screen.APP_DETAIL, target.app());
        } else {
            navigator.show(Navigator.Screen.DASHBOARD);
        }
    }

    private static void show(VBox box, boolean visible) {
        box.setVisible(visible);
        box.setManaged(visible);
    }
}
