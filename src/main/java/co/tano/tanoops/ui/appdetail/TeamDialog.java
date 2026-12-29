package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.deploy.TeamKeys;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Team access: who can log in to the app's server (as root and deploy), add a teammate's
 * public key, remove one. Adding asks for the app name: the key reaches production too.
 */
final class TeamDialog {

    private final AppContext context;
    private final LocalRegistry.Entry entry;
    private final Dialog<ButtonType> dialog = new Dialog<>();
    private final VBox rows = new VBox(6);
    private final TextField newKey = new TextField();
    private final Button addButton = new Button("Add");
    private final Label status = new Label();
    private String ownKey;
    private boolean busy;

    private TeamDialog(Window owner, AppContext context, LocalRegistry.Entry entry) {
        this.context = context;
        this.entry = entry;
        dialog.initOwner(owner);
        dialog.setTitle("Team access");
        dialog.setHeaderText(entry.app().name() + " · who can log in to " + entry.server().host());
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        Label help = new Label("Each key can log in to the server as root and deploy, so it can change every "
                + "environment, production included. A teammate copies their key from TanoOps → Settings → Your "
                + "public key, then uses Add existing app.");
        help.setWrapText(true);
        help.getStyleClass().add("muted");
        newKey.setPromptText("ssh-ed25519 AAAA… tanoops-name");
        newKey.getStyleClass().add("mono");
        HBox.setHgrow(newKey, Priority.ALWAYS);
        addButton.setOnAction(e -> add());
        newKey.textProperty().addListener((o, a, b) -> updateButtons());
        status.setWrapText(true);
        Label addTitle = new Label("Add a teammate's key");
        addTitle.getStyleClass().add("section-title");

        VBox content = new VBox(12, help, rows, addTitle, new HBox(8, newKey, addButton), status);
        content.setPrefWidth(620);
        dialog.getDialogPane().setContent(content);
    }

    /** Shows the dialog until it is closed. */
    static void show(Window owner, AppContext context, LocalRegistry.Entry entry) {
        TeamDialog d = new TeamDialog(owner, context, entry);
        d.load();
        d.dialog.showAndWait();
    }

    private void load() {
        work("Reading who can log in…", () -> {
            if (ownKey == null) {
                ownKey = context.servers().publicKey().line();
            }
            return context.apps().teamKeys(entry);
        }, this::showKeys);
    }

    private void showKeys(List<TeamKeys.Key> keys) {
        rows.getChildren().clear();
        for (TeamKeys.Key key : keys) {
            boolean mine = TeamKeys.sameKey(key.line(), ownKey);
            Label who = new Label((key.comment().isEmpty() ? "(no name)" : key.comment()) + (mine ? "  (you)" : ""));
            who.getStyleClass().add("section-title");
            Label fp = new Label(key.type() + "  " + key.fingerprint());
            fp.getStyleClass().addAll("muted", "mono");
            Pane gap = new Pane();
            HBox.setHgrow(gap, Priority.ALWAYS);
            Button remove = new Button("Remove");
            remove.setDisable(mine || keys.size() < 2);
            remove.setOnAction(e -> remove(key));
            HBox row = new HBox(8, new VBox(2, who, fp), gap, remove);
            row.setAlignment(Pos.CENTER_LEFT);
            rows.getChildren().add(row);
        }
        status.setText(keys.size() + (keys.size() == 1 ? " key can" : " keys can") + " log in.");
    }

    private void add() {
        String line = TeamKeys.normalize(newKey.getText()).orElse(null);
        if (line == null) {
            status.setText("That is not a TanoOps public key. It is one line starting with ssh-ed25519, copied "
                    + "from TanoOps → Settings → Your public key.");
            return;
        }
        String who = line.split(" ", 3)[2];
        String name = entry.app().name();
        if (!ConfirmDialog.confirmTyped(window(), "Give " + who + " access", who + " will be able to log in to "
                + entry.server().host() + " as root and change every environment of " + name
                + ", production included.", "Give access", name)) {
            return;
        }
        work("Adding " + who + "…", () -> {
            context.apps().addTeamKey(entry, line, name, l -> { });
            return context.apps().teamKeys(entry);
        }, keys -> {
            newKey.clear();
            showKeys(keys);
            status.setText(who + " can now log in. Tell them to use Add existing app with " + entry.server().host()
                    + ".");
        });
    }

    private void remove(TeamKeys.Key key) {
        String who = key.comment().isEmpty() ? key.fingerprint() : key.comment();
        if (!ConfirmDialog.confirm(window(), "Remove " + who, who + " will no longer be able to log in to "
                + entry.server().host() + ". Their TanoOps still lists the app but cannot reach it.", "Remove")) {
            return;
        }
        work("Removing " + who + "…", () -> {
            context.apps().removeTeamKey(entry, key, ownKey, l -> { });
            return context.apps().teamKeys(entry);
        }, keys -> {
            showKeys(keys);
            status.setText(who + " was removed.");
        });
    }

    private <T> void work(String what, Callable<T> task, Consumer<T> onDone) {
        busy = true;
        updateButtons();
        rows.setDisable(true);
        status.setText(what);
        context.executor().run(task, result -> {
            busy = false;
            rows.setDisable(false);
            updateButtons();
            onDone.accept(result);
        }, error -> {
            busy = false;
            rows.setDisable(false);
            updateButtons();
            status.setText(Errors.describe(error));
        });
    }

    private void updateButtons() {
        addButton.setDisable(busy || newKey.getText().isBlank());
    }

    private Window window() {
        return dialog.getDialogPane().getScene().getWindow();
    }
}
