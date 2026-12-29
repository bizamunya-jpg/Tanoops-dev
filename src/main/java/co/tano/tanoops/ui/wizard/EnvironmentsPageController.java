package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javafx.fxml.FXML;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;

/**
 * Wizard page: Branch, domains and ports for test, staging and production.
 *
 * <p>One column per environment. The main domain fills in the domains that have not been
 * edited by hand; branches and ports start from the defaults.
 */
public class EnvironmentsPageController implements WizardPage {

    private static final List<String> ROWS = List.of("Set up", "Branch", "Frontend domain", "Backend domain",
            "Frontend port", "Backend port");

    /** The fields of one environment's column. */
    private static final class Column {
        final String name;
        final CheckBox include = new CheckBox();
        final TextField branch = new TextField();
        final TextField frontend = new TextField();
        final TextField backend = new TextField();
        final TextField frontendPort = new TextField();
        final TextField backendPort = new TextField();
        boolean frontendEdited;
        boolean backendEdited;

        Column(String name) {
            this.name = name;
            include.setSelected(true);
            include.setText(name.equals("prod") ? "production" : name);
            branch.setText(WizardDefaults.branch(name));
            Ports ports = Ports.defaultFor(name);
            frontendPort.setText(Integer.toString(ports.frontend()));
            backendPort.setText(Integer.toString(ports.backend()));
            frontend.setPromptText(WizardDefaults.frontendDomain(name, "myapp.co.zw"));
            backend.setPromptText(WizardDefaults.backendDomain(name, "myapp.co.zw"));
            frontend.setOnKeyTyped(e -> frontendEdited = true);
            backend.setOnKeyTyped(e -> backendEdited = true);
            include.selectedProperty().addListener((o, a, on) -> {
                for (TextField f : List.of(branch, frontend, backend, frontendPort, backendPort)) {
                    f.setDisable(!on);
                }
            });
        }

        Environment build() {
            return new Environment(name, branch.getText().strip(), frontend.getText().strip(),
                    backend.getText().strip(), new Ports(port(frontendPort, "frontend"), port(backendPort, "backend")));
        }

        private int port(TextField field, String which) {
            try {
                return Integer.parseInt(field.getText().strip());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + ": the " + which + " port must be a number.");
            }
        }
    }

    @FXML private TextField baseDomainField;
    @FXML private GridPane grid;

    private final Map<String, Column> columns = new LinkedHashMap<>();
    private Wizard wizard;

    @Override
    public void attach(Wizard wizard) {
        this.wizard = wizard;
        for (int r = 0; r < ROWS.size(); r++) {
            Label label = new Label(ROWS.get(r));
            label.getStyleClass().add("muted");
            grid.add(label, 0, r);
        }
        int c = 1;
        for (String name : Environment.NAMES) {
            Column column = new Column(name);
            columns.put(name, column);
            grid.add(column.include, c, 0);
            grid.add(column.branch, c, 1);
            grid.add(column.frontend, c, 2);
            grid.add(column.backend, c, 3);
            grid.add(column.frontendPort, c, 4);
            grid.add(column.backendPort, c, 5);
            c++;
        }
        baseDomainField.textProperty().addListener((o, a, base) -> fillDomains(base));
    }

    private void fillDomains(String base) {
        String b = base == null ? "" : base.strip();
        for (Column column : columns.values()) {
            if (!column.frontendEdited) {
                column.frontend.setText(b.isEmpty() ? "" : WizardDefaults.frontendDomain(column.name, b));
            }
            if (!column.backendEdited) {
                column.backend.setText(b.isEmpty() ? "" : WizardDefaults.backendDomain(column.name, b));
            }
        }
    }

    @Override
    public void shown() {
        if (baseDomainField.getText().isBlank()) {
            baseDomainField.requestFocus();
        }
    }

    @Override
    public void next(Runnable proceed) {
        List<Environment> environments = new ArrayList<>();
        try {
            for (Column column : columns.values()) {
                if (column.include.isSelected()) {
                    environments.add(column.build());
                }
            }
            if (environments.isEmpty()) {
                throw new IllegalArgumentException("Set up at least one environment.");
            }
            WizardState state = wizard.state();
            AppConfig app = state.app;
            state.app = new AppConfig(app.name(), app.repo(), app.healthPath(), environments);
            for (Environment env : environments) {
                if (state.deployed.containsKey(env.name())) {
                    continue; // keep the result; changing a deployed environment comes later (App detail)
                }
                state.values.computeIfAbsent(env.name(), n -> new LinkedHashMap<>());
            }
        } catch (IllegalArgumentException e) {
            wizard.fail(e.getMessage());
            return;
        }
        proceed.run();
    }
}
