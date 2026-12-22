package co.tano.tanoops.ui.signin;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.github.GitHubAuth.DeviceCode;
import co.tano.tanoops.github.GitHubException;
import co.tano.tanoops.github.SignInException;
import co.tano.tanoops.security.Keychain.KeychainException;
import co.tano.tanoops.service.SignInService;
import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.Pane;

/**
 * Sign in with GitHub: shows the device-flow code and waits for approval.
 *
 * <p>Order: master password (if set) → saved sign-in still valid? → device flow. All work
 * runs through {@link SignInService} on the background executor.
 */
public class SignInController {

    private final AppContext context;
    private final Navigator navigator;

    @FXML private Pane unlockPane;
    @FXML private PasswordField masterField;
    @FXML private Label unlockError;
    @FXML private Button unlockButton;
    @FXML private Pane busyPane;
    @FXML private Label busyLabel;
    @FXML private Pane startPane;
    @FXML private Pane codePane;
    @FXML private Label userCode;
    @FXML private Button copyButton;
    @FXML private Hyperlink verificationLink;
    @FXML private Label waitLabel;
    @FXML private Pane errorPane;
    @FXML private Label errorLabel;

    private DeviceCode code;
    /** Cancel flag of the sign-in attempt in progress; results of older attempts are ignored. */
    private AtomicBoolean attempt = new AtomicBoolean();
    private Timeline countdown;
    private Runnable retryAction = this::checkSavedSignIn;

    public SignInController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        if (context.masterPassword().isSet()) {
            showOnly(unlockPane);
            unlockError.setText("");
            masterField.requestFocus();
        } else {
            checkSavedSignIn();
        }
    }

    // --- Master password ---

    @FXML
    private void unlock() {
        char[] password = masterField.getText().toCharArray();
        if (password.length == 0) {
            return;
        }
        unlockButton.setDisable(true);
        unlockError.setText("Checking…");
        context.executor().run(() -> {
            try {
                return context.masterPassword().verify(password);
            } finally {
                Arrays.fill(password, '\0');
            }
        }, ok -> {
            unlockButton.setDisable(false);
            masterField.clear();
            if (ok) {
                checkSavedSignIn();
            } else {
                unlockError.setText("That is not the master password.");
                masterField.requestFocus();
            }
        }, error -> {
            unlockButton.setDisable(false);
            unlockError.setText(describe(error));
        });
    }

    @FXML
    private void forgotMasterPassword() {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "This removes the master password and signs you out of GitHub on this laptop. "
                        + "You can then sign in with GitHub again and set a new master password in Settings.",
                ButtonType.CANCEL, ButtonType.OK);
        confirm.setHeaderText("Reset the master password?");
        confirm.initOwner(unlockPane.getScene().getWindow());
        Optional<ButtonType> answer = confirm.showAndWait();
        if (answer.isEmpty() || answer.get() != ButtonType.OK) {
            return;
        }
        busy("Signing out…");
        context.executor().run(() -> {
            context.signIn().signOut();
            context.masterPassword().clear();
            return null;
        }, done -> showOnly(startPane), error -> fail(error, this::initialize));
    }

    // --- Saved sign-in ---

    private void checkSavedSignIn() {
        busy("Checking your GitHub sign-in…");
        context.executor().run(() -> context.signIn().resume(), account -> {
            if (account.isPresent()) {
                navigator.signedIn(account.get());
            } else {
                showOnly(startPane);
            }
        }, error -> fail(error, this::checkSavedSignIn));
    }

    // --- Device flow ---

    @FXML
    private void startSignIn() {
        AtomicBoolean cancelled = new AtomicBoolean();
        attempt = cancelled;
        busy("Asking GitHub for a code…");
        context.executor().run(() -> context.signIn().start(), deviceCode -> {
            if (attempt != cancelled) {
                return;
            }
            showCode(deviceCode);
            waitForApproval(deviceCode, cancelled);
        }, error -> {
            if (attempt == cancelled) {
                fail(error, this::startSignIn);
            }
        });
    }

    private void showCode(DeviceCode deviceCode) {
        code = deviceCode;
        userCode.setText(deviceCode.userCode());
        copyButton.setText("Copy");
        verificationLink.setText(deviceCode.verificationUri().toString());
        showOnly(codePane);
        startCountdown(Instant.now().plus(deviceCode.expiresIn()));
    }

    private void waitForApproval(DeviceCode deviceCode, AtomicBoolean cancelled) {
        context.executor().run(() -> context.signIn().finish(deviceCode, cancelled::get), account -> {
            if (attempt == cancelled) {
                stopCountdown();
                navigator.signedIn(account);
            }
        }, error -> {
            if (attempt != cancelled) {
                return;
            }
            stopCountdown();
            if (error instanceof SignInException e && e.reason() == SignInException.Reason.CANCELLED) {
                showOnly(startPane);
            } else {
                fail(error, this::startSignIn);
            }
        });
    }

    @FXML
    private void copyCode() {
        if (code != null) {
            ClipboardContent content = new ClipboardContent();
            content.putString(code.userCode());
            Clipboard.getSystemClipboard().setContent(content);
            copyButton.setText("Copied");
        }
    }

    @FXML
    private void openGitHub() {
        if (code != null) {
            copyCode();
            context.hostServices().showDocument(code.verificationUri().toString());
        }
    }

    @FXML
    private void cancelSignIn() {
        attempt.set(true);
        attempt = new AtomicBoolean();
        stopCountdown();
        code = null;
        showOnly(startPane);
    }

    // --- Shared ---

    @FXML
    private void retry() {
        retryAction.run();
    }

    private void startCountdown(Instant expires) {
        stopCountdown();
        Runnable update = () -> {
            Duration left = Duration.between(Instant.now(), expires);
            if (left.isNegative()) {
                left = Duration.ZERO;
            }
            waitLabel.setText(String.format("Waiting for you to approve on GitHub… (code valid for %d:%02d)",
                    left.toMinutes(), left.toSecondsPart()));
        };
        update.run();
        countdown = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), e -> update.run()));
        countdown.setCycleCount(Timeline.INDEFINITE);
        countdown.play();
    }

    private void stopCountdown() {
        if (countdown != null) {
            countdown.stop();
            countdown = null;
        }
    }

    private void busy(String message) {
        busyLabel.setText(message);
        showOnly(busyPane);
    }

    private void fail(Throwable error, Runnable retry) {
        retryAction = retry;
        errorLabel.setText(describe(error));
        showOnly(errorPane);
    }

    private void showOnly(Node pane) {
        for (Node p : List.of(unlockPane, busyPane, startPane, codePane, errorPane)) {
            p.setVisible(p == pane);
            p.setManaged(p == pane);
        }
    }

    /** A message the user can act on; never a stack trace. */
    static String describe(Throwable error) {
        if (error instanceof SignInException || error instanceof GitHubException) {
            return error.getMessage();
        }
        if (error instanceof KeychainException) {
            return "TanoOps could not use this computer's keychain: " + error.getMessage()
                    + ". Unlock the keychain (or allow access when asked) and try again.";
        }
        if (error instanceof HttpTimeoutException || error instanceof ConnectException
                || error instanceof UnknownHostException) {
            return "Cannot reach GitHub. Check your internet connection and try again.";
        }
        if (error instanceof IOException) {
            return "Something went wrong talking to GitHub: " + error.getMessage();
        }
        if (error instanceof InterruptedException) {
            return "Stopped.";
        }
        return "Unexpected problem: " + error;
    }
}
