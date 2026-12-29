package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.service.DeployService;
import co.tano.tanoops.ssh.SshConnection;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * Wizard page: certbot certificates for every domain.
 *
 * <p>Checks first that each domain points at the server (a hint only: DNS on this laptop
 * may be cached), then runs certbot per environment. Skipping is allowed.
 */
public class HttpsPageController implements WizardPage {

    /** What DNS says about one domain. */
    record DnsResult(String domain, Set<String> addresses, boolean pointsHere) {
    }

    @FXML private Label intro;
    @FXML private VBox rows;
    @FXML private TextField emailField;
    @FXML private Button dnsButton;
    @FXML private Button httpsButton;

    private final Map<String, Label[]> domainRows = new LinkedHashMap<>();
    private final Map<String, Label[]> envRows = new LinkedHashMap<>();
    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
    }

    @Override
    public void shown() {
        WizardState state = wizard.state();
        intro.setText("Point each domain at " + state.server.host()
                + " (a DNS A record), then get certificates for HTTPS.");
        rows.getChildren().clear();
        domainRows.clear();
        envRows.clear();
        for (Environment env : state.environments()) {
            Label envSymbol = symbolLabel(state.httpsDone.contains(env.name()) ? "✓" : "○");
            Label envMessage = new Label(state.httpsDone.contains(env.name()) ? "HTTPS on" : "");
            Label title = new Label(env.name().equals("prod") ? "production" : env.name());
            title.getStyleClass().add("section-title");
            title.setMinWidth(100);
            rows.getChildren().add(new HBox(10, envSymbol, title, envMessage));
            envRows.put(env.name(), new Label[] {envSymbol, envMessage});
            for (String domain : List.of(env.frontendDomain(), env.backendDomain())) {
                Label symbol = symbolLabel("…");
                Label name = new Label(domain);
                name.setMinWidth(260);
                name.getStyleClass().add("mono");
                Label message = new Label("checking DNS…");
                message.getStyleClass().add("muted");
                HBox row = new HBox(10, new Label("   "), symbol, name, message);
                rows.getChildren().add(row);
                domainRows.put(domain, new Label[] {symbol, message});
            }
        }
        wizard.canNext(true);
        httpsButton.setDisable(allDone());
        checkDns();
    }

    private static Label symbolLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("check-symbol");
        return label;
    }

    private boolean allDone() {
        WizardState state = wizard.state();
        return state.environments().stream().allMatch(e -> state.httpsDone.contains(e.name()));
    }

    @FXML
    private void checkDns() {
        String host = wizard.state().server.host();
        List<String> domains = new ArrayList<>(domainRows.keySet());
        dnsButton.setDisable(true);
        // Not through wizard.run: a DNS lookup must not block the navigation.
        wizard.context().executor().run(() -> {
            Set<String> server = addresses(host);
            List<DnsResult> results = new ArrayList<>();
            for (String d : domains) {
                Set<String> found = addresses(d);
                results.add(new DnsResult(d, found, !found.isEmpty() && found.stream().anyMatch(server::contains)));
            }
            return results;
        }, results -> {
            dnsButton.setDisable(false);
            for (DnsResult r : results) {
                Label[] labels = domainRows.get(r.domain());
                if (labels == null) {
                    continue;
                }
                if (r.pointsHere()) {
                    set(labels, "✓", "check-ok", "points at this server");
                } else if (r.addresses().isEmpty()) {
                    set(labels, "!", "check-warn", "not found in DNS yet");
                } else {
                    set(labels, "!", "check-warn", "points at " + String.join(", ", r.addresses()));
                }
            }
        }, error -> dnsButton.setDisable(false));
    }

    private static Set<String> addresses(String name) {
        try {
            return Arrays.stream(InetAddress.getAllByName(name)).map(InetAddress::getHostAddress)
                    .collect(Collectors.toSet());
        } catch (UnknownHostException e) {
            return Set.of();
        }
    }

    @FXML
    private void getCertificates() {
        WizardState state = wizard.state();
        AppConfig app = state.app;
        DeployService deploys = wizard.context().deploys();
        String email = emailField.getText().isBlank() ? null : emailField.getText().strip();
        List<Environment> todo = state.environments().stream().filter(e -> !state.httpsDone.contains(e.name()))
                .toList();
        httpsButton.setDisable(true);
        wizard.run("Getting certificates…", () -> {
            SshConnection connection = state.keyConnection(wizard.context().servers());
            for (Environment env : todo) {
                Platform.runLater(() -> set(envRows.get(env.name()), "●", "check-running", "requesting…"));
                try {
                    deploys.enableHttps(connection, app, env, email, wizard::log);
                    Platform.runLater(() -> {
                        state.httpsDone.add(env.name());
                        set(envRows.get(env.name()), "✓", "check-ok", "HTTPS on");
                    });
                } catch (Exception e) {
                    Platform.runLater(() -> set(envRows.get(env.name()), "✗", "check-fail", Errors.describe(e)));
                    throw e;
                }
            }
            return null;
        }, done -> httpsButton.setDisable(allDone()), error -> {
            httpsButton.setDisable(false);
            wizard.fail(Errors.describe(error));
            wizard.retry(this::getCertificates);
        });
    }

    @Override
    public void next(Runnable proceed) {
        if (!allDone() && !ConfirmDialog.confirm(wizard.window(), "Continue without HTTPS?",
                "Some environments have no certificate yet, so browsers will show them as not secure. "
                        + "You can add HTTPS later from the app's page.", "Continue without")) {
            return;
        }
        proceed.run();
    }

    private static void set(Label[] labels, String symbol, String style, String message) {
        if (labels == null) {
            return;
        }
        labels[0].setText(symbol);
        labels[0].getStyleClass().removeIf(s -> s.startsWith("check-") && !s.equals("check-symbol"));
        labels[0].getStyleClass().add(style);
        labels[1].setText(message);
        labels[1].getStyleClass().remove("muted");
    }
}
