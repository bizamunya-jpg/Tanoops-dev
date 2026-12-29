package co.tano.tanoops.ui.settings;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.app.TanoOpsApp;
import co.tano.tanoops.security.MasterPassword;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.ssh.HostKeyStore;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Account, public key (with copy), apps on this computer, known servers, master
 * password, and where TanoOps keeps its files. Work goes through services, never SSH
 * from here.
 */
public class SettingsController {

    private final AppContext context;
    private final Navigator navigator;
    private List<LocalRegistry.Entry> apps = List.of();

    @FXML private Label message;
    @FXML private Label accountText;
    @FXML private Button signOutButton;
    @FXML private TextField keyLine;
    @FXML private Button copyButton;
    @FXML private Label keyFingerprint;
    @FXML private VBox appRows;
    @FXML private VBox serverRows;
    @FXML private Label masterText;
    @FXML private Button masterSetButton;
    @FXML private Button masterRemoveButton;
    @FXML private Label filesText;

    public SettingsController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        message.setText("");
        showAccount();
        loadKey();
        loadApps();
        showMasterPassword();
        Path folder = AppContext.dataFolder();
        filesText.setText("TanoOps keeps its list of apps (apps.json), known servers (known_hosts) and the master "
                + "password check in " + folder + ". No .env values or secrets are stored there; your key and "
                + "GitHub sign-in are in this computer's keychain.\n\nDeploy logs are on each server in "
                + "/var/log/tanoops/deploy.log; open an app and choose Logs to read them.");
    }

    // ---- Account -------------------------------------------------------------------

    private void showAccount() {
        var account = context.account();
        if (account.isPresent()) {
            accountText.setText("Signed in to GitHub as " + account.get().user().login() + ".");
            signOutButton.setVisible(true);
        } else {
            accountText.setText(TanoOpsApp.signInEnabled() ? "Not signed in to GitHub."
                    : "GitHub sign-in is turned off in this version, so features that use GitHub (reading "
                    + ".env.example, protecting production, the build check) are not available.");
            signOutButton.setVisible(false);
        }
        signOutButton.setManaged(signOutButton.isVisible());
    }

    @FXML
    private void signOut() {
        if (!ConfirmDialog.confirm(window(), "Sign out of GitHub", "TanoOps forgets your GitHub sign-in on this "
                + "computer. Your SSH key stays, so your servers keep working after you sign in again.", "Sign out")) {
            return;
        }
        context.executor().run(() -> {
            context.signIn().signOut();
            return true;
        }, done -> navigator.signedOut(), error -> message.setText("Could not sign out: " + Errors.describe(error)));
    }

    // ---- Public key ------------------------------------------------------------------

    private void loadKey() {
        keyLine.setText("Reading your key…");
        copyButton.setDisable(true);
        context.executor().run(() -> context.servers().publicKey(), (ServerService.PublicKeyInfo key) -> {
            keyLine.setText(key.line());
            keyFingerprint.setText("Fingerprint " + key.fingerprint());
            copyButton.setDisable(false);
        }, error -> {
            keyLine.setText("");
            keyFingerprint.setText("Could not read your key: " + Errors.describe(error));
        });
    }

    @FXML
    private void copyKey() {
        ClipboardContent content = new ClipboardContent();
        content.putString(keyLine.getText());
        Clipboard.getSystemClipboard().setContent(content);
        message.setText("Your public key is copied. Send it to the person who set up the server.");
    }

    // ---- Apps and known servers ----------------------------------------------------

    private void loadApps() {
        context.executor().run(() -> context.apps().apps(), list -> {
            apps = list;
            showApps();
            showServers();
        }, error -> {
            message.setText("Could not read the app list: " + Errors.describe(error));
            showServers();
        });
    }

    private void showApps() {
        appRows.getChildren().clear();
        if (apps.isEmpty()) {
            appRows.getChildren().add(muted("No apps yet."));
            return;
        }
        for (LocalRegistry.Entry e : apps) {
            String name = e.app().name();
            Button remove = new Button("Remove from this computer");
            remove.setOnAction(ev -> forgetApp(name));
            appRows.getChildren().add(row(name + "  ·  " + e.app().repo() + "  ·  " + address(e.server().host(),
                    e.server().port()), remove));
        }
    }

    private void forgetApp(String name) {
        if (!ConfirmDialog.confirm(window(), "Remove " + name, name + " disappears from this TanoOps only. Nothing "
                + "changes on the server; you can add it again with Add existing app.", "Remove " + name)) {
            return;
        }
        context.executor().run(() -> context.apps().forget(name), removed -> {
            message.setText(name + " was removed from this computer.");
            loadApps();
        }, error -> message.setText("Could not remove " + name + ": " + Errors.describe(error)));
    }

    private void showServers() {
        serverRows.getChildren().clear();
        List<HostKeyStore.Known> known = context.hostKeys().list();
        if (known.isEmpty()) {
            serverRows.getChildren().add(muted("No servers yet."));
            return;
        }
        for (HostKeyStore.Known k : known) {
            String usedBy = apps.stream()
                    .filter(e -> e.server().host().equals(k.host()) && e.server().port() == k.port())
                    .map(e -> e.app().name())
                    .collect(Collectors.joining(", "));
            Button forget = new Button("Forget");
            forget.setOnAction(ev -> forgetServer(k, usedBy));
            HBox row = row(address(k.host(), k.port()) + (usedBy.isEmpty() ? "" : "  ·  " + usedBy), forget);
            Label fp = new Label(k.fingerprint());
            fp.getStyleClass().addAll("muted", "mono");
            serverRows.getChildren().add(new VBox(2, row, fp));
        }
    }

    private void forgetServer(HostKeyStore.Known k, String usedBy) {
        String name = address(k.host(), k.port());
        if (!ConfirmDialog.confirm(window(), "Forget " + name, "Do this only if the server's owner confirms it was "
                + "reinstalled. TanoOps then asks you to confirm the new fingerprint on the next connection"
                + (usedBy.isEmpty() ? "." : " (used by " + usedBy + ").") + " If nobody reinstalled it, a changed "
                + "key may mean someone is intercepting the connection: ask a lead first.", "Forget " + name)) {
            return;
        }
        context.hostKeys().forget(k.host(), k.port());
        context.sshPool().evict(k.host(), k.port(), ServerService.ADMIN_USER); // drop a connection to the old key
        message.setText(name + " was forgotten. Connect again to confirm its new fingerprint.");
        showServers();
    }

    // ---- Master password -------------------------------------------------------------

    private void showMasterPassword() {
        boolean set = context.masterPassword().isSet();
        String when = TanoOpsApp.signInEnabled() ? "TanoOps asks for it each time it opens, before it uses your "
                + "GitHub sign-in."
                : "It is asked on the sign-in screen, which is turned off in this version, so TanoOps does not ask "
                + "for it yet.";
        masterText.setText((set ? "A master password is set. " : "No master password is set. ") + when);
        masterSetButton.setText(set ? "Change" : "Set");
        masterRemoveButton.setVisible(set);
        masterRemoveButton.setManaged(set);
    }

    @FXML
    private void setMasterPassword() {
        boolean set = context.masterPassword().isSet();
        Optional<char[][]> typed = MasterPasswordDialog.show(window(), set);
        if (typed.isEmpty()) {
            return;
        }
        char[] current = typed.get()[0];
        char[] fresh = typed.get()[1];
        busyMaster(true, "Saving…");
        context.executor().run(() -> {
            try {
                MasterPassword mp = context.masterPassword();
                if (set && !mp.verify(current)) {
                    return false;
                }
                mp.set(fresh);
                return true;
            } finally {
                Arrays.fill(current, '\0');
                Arrays.fill(fresh, '\0');
            }
        }, ok -> {
            busyMaster(false, "");
            showMasterPassword();
            message.setText(ok ? "The master password is saved." : "That is not the current master password; "
                    + "nothing was changed.");
        }, error -> {
            busyMaster(false, "");
            message.setText("Could not save the master password: " + Errors.describe(error));
        });
    }

    @FXML
    private void removeMasterPassword() {
        Optional<char[][]> typed = MasterPasswordDialog.askCurrent(window());
        if (typed.isEmpty()) {
            return;
        }
        char[] current = typed.get()[0];
        busyMaster(true, "Checking…");
        context.executor().run(() -> {
            try {
                if (!context.masterPassword().verify(current)) {
                    return false;
                }
                context.masterPassword().clear();
                return true;
            } finally {
                Arrays.fill(current, '\0');
            }
        }, ok -> {
            busyMaster(false, "");
            showMasterPassword();
            message.setText(ok ? "The master password is removed." : "That is not the master password; nothing "
                    + "was changed.");
        }, error -> {
            busyMaster(false, "");
            message.setText("Could not remove the master password: " + Errors.describe(error));
        });
    }

    private void busyMaster(boolean busy, String text) {
        masterSetButton.setDisable(busy);
        masterRemoveButton.setDisable(busy);
        if (busy) {
            message.setText(text);
        }
    }

    // ---- Files -------------------------------------------------------------------------

    @FXML
    private void openFolder() {
        Path folder = AppContext.dataFolder();
        if (!Files.isDirectory(folder)) {
            message.setText(folder + " does not exist yet; TanoOps creates it when it saves the first app.");
            return;
        }
        context.hostServices().showDocument(folder.toUri().toString());
    }

    // ---- Helpers -----------------------------------------------------------------------

    private static HBox row(String text, Button action) {
        Label label = new Label(text);
        label.setWrapText(true);
        Pane gap = new Pane();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(8, label, gap, action);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        return row;
    }

    private static Label muted(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        return label;
    }

    private static String address(String host, int port) {
        return port == 22 ? host : host + ":" + port;
    }

    private Window window() {
        return message.getScene().getWindow();
    }

    @FXML
    private void back() {
        navigator.show(Navigator.Screen.DASHBOARD);
    }

    /** Asks for the current (if any) and the new master password, twice. */
    static final class MasterPasswordDialog {

        private MasterPasswordDialog() {
        }

        /** {current (empty if none), new}, or empty if cancelled. */
        static Optional<char[][]> show(Window owner, boolean hasCurrent) {
            PasswordField current = new PasswordField();
            PasswordField fresh = new PasswordField();
            PasswordField again = new PasswordField();
            Label problem = new Label();
            problem.getStyleClass().add("error");
            VBox content = new VBox(8);
            if (hasCurrent) {
                content.getChildren().addAll(new Label("Current master password"), current);
            }
            content.getChildren().addAll(new Label("New master password (at least " + MasterPassword.MIN_LENGTH
                    + " characters)"), fresh, new Label("New master password again"), again, problem);
            ButtonType save = new ButtonType("Save", ButtonBar.ButtonData.OK_DONE);
            Dialog<ButtonType> dialog = dialog(owner, hasCurrent ? "Change the master password"
                    : "Set a master password", content, save);
            Runnable check = () -> {
                String p = problemWith(fresh.getText(), again.getText());
                problem.setText(p == null || fresh.getText().isEmpty() ? "" : p);
                dialog.getDialogPane().lookupButton(save).setDisable(p != null
                        || (hasCurrent && current.getText().isEmpty()));
            };
            current.textProperty().addListener((o, a, b) -> check.run());
            fresh.textProperty().addListener((o, a, b) -> check.run());
            again.textProperty().addListener((o, a, b) -> check.run());
            check.run();
            boolean ok = dialog.showAndWait().filter(save::equals).isPresent();
            char[][] result = {current.getText().toCharArray(), fresh.getText().toCharArray()};
            current.clear();
            fresh.clear();
            again.clear();
            return ok ? Optional.of(result) : Optional.empty();
        }

        /** {current}, or empty if cancelled. */
        static Optional<char[][]> askCurrent(Window owner) {
            PasswordField current = new PasswordField();
            ButtonType remove = new ButtonType("Remove", ButtonBar.ButtonData.OK_DONE);
            Dialog<ButtonType> dialog = dialog(owner, "Remove the master password",
                    new VBox(8, new Label("Current master password"), current), remove);
            dialog.getDialogPane().lookupButton(remove).disableProperty().bind(current.textProperty().isEmpty());
            boolean ok = dialog.showAndWait().filter(remove::equals).isPresent();
            char[][] result = {current.getText().toCharArray()};
            current.clear();
            return ok ? Optional.of(result) : Optional.empty();
        }

        /** Why the new password cannot be used, or null if it can. */
        static String problemWith(String fresh, String again) {
            if (fresh.length() < MasterPassword.MIN_LENGTH) {
                return "Use at least " + MasterPassword.MIN_LENGTH + " characters.";
            }
            if (!fresh.equals(again)) {
                return "The two new passwords are not the same.";
            }
            return null;
        }

        private static Dialog<ButtonType> dialog(Window owner, String title, VBox content, ButtonType action) {
            Dialog<ButtonType> dialog = new Dialog<>();
            dialog.initOwner(owner);
            dialog.setTitle(title);
            dialog.setHeaderText(title);
            dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, action);
            dialog.getDialogPane().setContent(content);
            return dialog;
        }
    }
}
