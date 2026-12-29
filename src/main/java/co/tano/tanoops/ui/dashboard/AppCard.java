package co.tano.tanoops.ui.dashboard;

import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.HealthReport;
import co.tano.tanoops.model.HealthReport.EnvironmentStatus;
import co.tano.tanoops.service.HealthService;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.Format;
import java.time.Instant;
import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Draws one app's card on the dashboard: server online, CPU, RAM, disk; per environment
 * branch, commit, last deploy and health. Click opens the app.
 */
public final class AppCard {

    private AppCard() {
    }

    /**
     * @param checked the newest status, or null while the first check runs
     */
    public static VBox of(LocalRegistry.Entry entry, HealthService.Checked checked, Instant now, Runnable onOpen) {
        Label name = new Label(entry.app().name());
        name.getStyleClass().add("card-title");
        Label badge = badge(checked);
        Pane spacer = new Pane();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox top = new HBox(8, name, spacer, badge);

        Label repo = new Label(entry.app().repo() + " · server " + entry.server().host());
        repo.getStyleClass().add("muted");
        VBox card = new VBox(6, top, repo);

        if (checked != null && !checked.online()) {
            Label error = new Label(Errors.describe(checked.error()));
            error.getStyleClass().add("error");
            error.setWrapText(true);
            card.getChildren().add(error);
        } else if (checked != null) {
            Label machine = new Label(Format.machine(checked.report().machine()));
            machine.getStyleClass().add("muted");
            card.getChildren().add(machine);
        }

        GridPane envs = new GridPane();
        envs.setHgap(10);
        envs.setVgap(3);
        int row = 0;
        for (Environment env : entry.app().environments()) {
            EnvironmentStatus status = checked != null && checked.online()
                    ? checked.report().environment(env.name()) : null;
            Label envName = new Label(Format.envName(env.name()));
            envName.getStyleClass().add("section-title");
            Label branch = new Label(env.branch() + (status == null || status.commit() == null ? ""
                    : " @ " + status.shortCommit()));
            branch.getStyleClass().add("mono");
            Label health = new Label(status == null ? "…" : Format.health(status));
            if (status != null) {
                health.getStyleClass().add(healthStyle(status));
            }
            Label last = new Label(status == null ? "" : status.state() == HealthReport.State.PAUSED
                    ? "deploys paused" : status.last().map(r -> Format.deploy(r, now)).orElse(paused(status)));
            last.getStyleClass().add("muted");
            envs.addRow(row++, envName, branch, health, last);
        }
        card.getChildren().add(envs);

        card.getStyleClass().add("app-card");
        card.setPrefWidth(400);
        card.setCursor(Cursor.HAND);
        card.setOnMouseClicked(e -> onOpen.run());
        return card;
    }

    private static Label badge(HealthService.Checked checked) {
        Label badge = new Label();
        badge.getStyleClass().add("badge");
        if (checked == null) {
            badge.setText("checking…");
            badge.getStyleClass().add("check-todo");
        } else if (!checked.online()) {
            badge.setText("✗ offline");
            badge.getStyleClass().add("check-fail");
        } else {
            HealthReport.Level level = checked.level();
            badge.setText(switch (level) {
                case OK -> "✓ online";
                case WARNING -> "! needs a look";
                case PROBLEM -> "✗ problem";
            });
            badge.getStyleClass().add(Format.styleOf(level));
        }
        return badge;
    }

    static String healthStyle(EnvironmentStatus status) {
        return switch (status.health()) {
            case HEALTHY -> "check-ok";
            case DOWN -> "check-fail";
            case UNKNOWN -> "check-todo";
        };
    }

    private static String paused(EnvironmentStatus status) {
        return switch (status.state()) {
            case PAUSED -> "deploys paused";
            case ROLLED_BACK -> "rolled back";
            default -> "";
        };
    }
}
