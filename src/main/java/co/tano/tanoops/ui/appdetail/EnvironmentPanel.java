package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.HealthReport.EnvironmentStatus;
import co.tano.tanoops.ui.common.Format;
import java.time.Instant;
import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Status, recent deploys and actions for one environment.
 */
public final class EnvironmentPanel {

    private final Environment env;
    private final VBox root = new VBox(8);
    private final Label health = new Label("…");
    private final Label commit = new Label();
    private final Label state = new Label();
    private final VBox containers = new VBox(2);
    private final VBox deploys = new VBox(2);

    /** What the panel's buttons do. */
    public record Actions(Runnable logs, Runnable diagnose, Runnable editValues, Runnable rollback,
            Runnable redeploy, Runnable settings, Runnable https) {
    }

    private final MenuButton change = new MenuButton("Change");

    public EnvironmentPanel(Environment env, Actions actions) {
        this.env = env;
        Label title = new Label(Format.envName(env.name()));
        title.getStyleClass().add("card-title");
        HBox top = new HBox(8, title, health);

        Label domains = new Label(env.frontendDomain() + "\n" + env.backendDomain());
        domains.getStyleClass().add("muted");
        Label branch = new Label("Branch " + env.branch() + " · ports " + env.ports().frontend() + "/"
                + env.ports().backend());
        branch.getStyleClass().add("muted");
        commit.getStyleClass().add("mono");
        commit.setWrapText(true);
        state.setWrapText(true);

        Label containersTitle = new Label("Containers");
        containersTitle.getStyleClass().add("section-title");
        Label deploysTitle = new Label("Recent deploys");
        deploysTitle.getStyleClass().add("section-title");
        deploys.getChildren().add(muted("Loading…"));

        Button logs = new Button("Logs");
        logs.setOnAction(e -> actions.logs().run());
        Button diagnose = new Button("Why is it down?");
        diagnose.setOnAction(e -> actions.diagnose().run());
        change.getItems().addAll(
                item("Edit values…", actions.editValues()),
                item("Roll back…", actions.rollback()),
                item("Deploy again", actions.redeploy()),
                new SeparatorMenuItem(),
                item("Change branch, domains or ports…", actions.settings()),
                item("Set up HTTPS…", actions.https()));
        HBox buttons = new HBox(8, logs, diagnose, change);

        root.getChildren().addAll(top, domains, branch, commit, state, containersTitle, containers, deploysTitle,
                deploys, buttons);
        root.getStyleClass().add("app-card");
        root.setPrefWidth(320);
        root.setMinWidth(240);
        HBox.setHgrow(root, Priority.ALWAYS);
    }

    public VBox view() {
        return root;
    }

    public Environment environment() {
        return env;
    }

    /** Shows what the server reported; null when the server could not be reached. */
    public void update(EnvironmentStatus status) {
        health.getStyleClass().removeAll("check-ok", "check-fail", "check-todo", "check-warn");
        state.getStyleClass().remove("check-warn");
        containers.getChildren().clear();
        if (status == null) {
            health.setText("– unknown");
            health.getStyleClass().add("check-todo");
            commit.setText("");
            state.setText("");
            return;
        }
        health.setText(Format.health(status));
        health.getStyleClass().add(switch (status.health()) {
            case HEALTHY -> "check-ok";
            case DOWN -> "check-fail";
            case UNKNOWN -> "check-todo";
        });
        commit.setText(status.commit() == null ? "" : status.shortCommit() + "  " + status.subject());
        state.setText(switch (status.state()) {
            case PAUSED -> "Deploys are paused: files were edited on the server.";
            case ROLLED_BACK -> "Rolled back: the next push deploys again.";
            case NOT_SET_UP -> "Not set up on the server.";
            case READY -> status.health() == HealthReport.Health.DOWN
                    ? "Frontend " + code(status.frontendCode()) + ", backend " + code(status.backendCode()) : "";
        });
        if (status.state() != HealthReport.State.READY || status.health() == HealthReport.Health.DOWN) {
            state.getStyleClass().add("check-warn");
        }
        if (status.containers().isEmpty() && status.state() != HealthReport.State.NOT_SET_UP) {
            containers.getChildren().add(muted("None running"));
        }
        for (HealthReport.Container c : status.containers()) {
            Label line = new Label((c.ok() ? "✓ " : "✗ ") + c.name() + " · " + c.status());
            line.getStyleClass().add(c.ok() ? "check-ok" : "check-fail");
            containers.getChildren().add(line);
        }
    }

    public void deploys(List<DeployRecord> records, Instant now) {
        deploys.getChildren().clear();
        if (records.isEmpty()) {
            deploys.getChildren().add(muted("No deploys yet"));
        }
        for (DeployRecord r : records) {
            Label line = new Label(r.shortCommit() + "  " + Format.deploy(r, now)
                    + (r.message().isEmpty() ? "" : " · " + r.message()));
            line.getStyleClass().add(r.success() ? "check-ok" : r.result() == DeployRecord.Result.FAILED
                    ? "check-fail" : "check-warn");
            line.setWrapText(true);
            deploys.getChildren().add(line);
        }
    }

    /** While an operation runs, the others wait. */
    public void setBusy(boolean busy) {
        change.setDisable(busy);
    }

    public void deploysFailed(String message) {
        deploys.getChildren().setAll(muted(message));
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.setOnAction(e -> action.run());
        return item;
    }

    private static String code(int code) {
        return code == 0 ? "does not answer" : "answers " + code;
    }

    private static Label muted(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        label.setWrapText(true);
        return label;
    }
}
