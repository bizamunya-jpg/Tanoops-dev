package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.deploy.ServerCheck;
import java.util.Locale;
import javafx.fxml.FXML;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * Wizard page: Read-only server check results.
 *
 * <p>Runs the check when shown (once per connection). Next is allowed only when nothing
 * is marked ✗.
 */
public class CheckPageController implements WizardPage {

    @FXML private Label summary;
    @FXML private VBox items;

    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
    }

    @Override
    public void shown() {
        ServerCheck.Report report = wizard.state().report;
        if (report == null) {
            check();
        } else {
            showReport(report);
        }
    }

    private void check() {
        wizard.canNext(false);
        wizard.retry(null);
        items.getChildren().clear();
        summary.setText("");
        WizardState state = wizard.state();
        wizard.run("Checking the server…",
                () -> wizard.context().servers().check(state.passwordConnection(), wizard::log),
                report -> {
                    state.report = report;
                    showReport(report);
                }, error -> {
                    wizard.fail(co.tano.tanoops.ui.common.Errors.describe(error));
                    wizard.retry(this::check);
                });
    }

    private void showReport(ServerCheck.Report report) {
        items.getChildren().clear();
        for (ServerCheck.Item item : report.items()) {
            Label symbol = new Label(item.status().symbol());
            symbol.getStyleClass().addAll("check-symbol", "check-" + item.status().name().toLowerCase(Locale.ROOT));
            Label message = new Label(item.message());
            message.setWrapText(true);
            items.getChildren().add(new HBox(10, symbol, message));
        }
        long blocking = report.withStatus(ServerCheck.Status.FAIL).size();
        long installs = report.withStatus(ServerCheck.Status.INSTALL).size();
        if (report.blocked()) {
            summary.setText(blocking + (blocking == 1 ? " item must" : " items must")
                    + " be fixed before TanoOps can prepare this server. Fix it, then Retry.");
            summary.getStyleClass().setAll("label", "section-title", "error");
            wizard.fail("The server is not ready.");
            wizard.canNext(false);
        } else {
            summary.setText("Ready to prepare" + (installs > 0 ? ": " + installs + " things will be installed." : "."));
            summary.getStyleClass().setAll("label", "section-title");
            wizard.canNext(true);
        }
        wizard.retry(this::check);
    }
}
