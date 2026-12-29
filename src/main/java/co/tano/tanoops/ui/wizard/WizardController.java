package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.LogArea;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * New-app wizard shell: Back/Next, step status, Retry, live log.
 *
 * <p>Pages do their work through services on the background executor (via
 * {@link Wizard#run}); none of them touches SSH directly.
 */
public class WizardController implements Wizard {

    enum StepState { TODO, CURRENT, DONE, FAILED, SKIPPED }

    private final AppContext context;
    private final Navigator navigator;
    private final WizardState state = new WizardState();
    private final LogArea logArea = new LogArea();
    private final Map<Page, Node> views = new EnumMap<>(Page.class);
    private final Map<Page, WizardPage> pages = new EnumMap<>(Page.class);
    private final Map<Page, StepState> steps = new EnumMap<>(Page.class);
    private final Map<Page, Label> stepLabels = new EnumMap<>(Page.class);

    @FXML private VBox stepList;
    @FXML private Label pageTitle;
    @FXML private StackPane pageHolder;
    @FXML private HBox busyBox;
    @FXML private Label busyLabel;
    @FXML private Label statusLabel;
    @FXML private Label errorLabel;
    @FXML private TitledPane logPane;
    @FXML private Button backButton;
    @FXML private Button retryButton;
    @FXML private Button nextButton;

    private Page current = Page.SERVER;
    private boolean busy;
    private boolean nextAllowed = true;
    private Runnable retryAction;

    public WizardController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        logPane.setContent(logArea.view());
        for (Page page : Page.values()) {
            FXMLLoader loader = new FXMLLoader(WizardController.class.getResource(page.fxml));
            try {
                views.put(page, loader.load());
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot load wizard page " + page, e);
            }
            WizardPage controller = loader.getController();
            controller.attach(this);
            pages.put(page, controller);
            steps.put(page, StepState.TODO);
            Label label = new Label();
            label.getStyleClass().add("wizard-step");
            stepLabels.put(page, label);
            stepList.getChildren().add(label);
        }
        show(Page.SERVER);
    }

    // ---- navigation ----

    private void show(Page page) {
        if (steps.get(current) == StepState.CURRENT) {
            steps.put(current, StepState.TODO);
        }
        current = page;
        if (steps.get(page) != StepState.DONE) {
            steps.put(page, StepState.CURRENT);
        }
        pageHolder.getChildren().setAll(views.get(page));
        pageTitle.setText("Step " + (page.ordinal() + 1) + " of " + Page.values().length + " · " + page.title);
        nextAllowed = true;
        retryAction = null;
        errorLabel.setText("");
        statusLabel.setText("");
        refresh();
        pages.get(page).shown();
        refresh();
    }

    @FXML
    private void next() {
        if (busy || !nextAllowed) {
            return;
        }
        if (current == Page.DONE) {
            finish();
            return;
        }
        Page from = current;
        pages.get(from).next(() -> {
            if (current == from) {
                advance();
            }
        });
    }

    @Override
    public void advance() {
        steps.put(current, StepState.DONE);
        Page next = current;
        do {
            next = Page.values()[next.ordinal() + 1];
        } while (steps.get(next) == StepState.SKIPPED && next != Page.DONE);
        show(next);
    }

    @FXML
    private void back() {
        previous().ifPresent(this::show);
    }

    private java.util.Optional<Page> previous() {
        for (int i = current.ordinal() - 1; i >= 0; i--) {
            Page p = Page.values()[i];
            if (state.prepared() && p.beforeLockdown()) {
                return java.util.Optional.empty();
            }
            if (steps.get(p) != StepState.SKIPPED) {
                return java.util.Optional.of(p);
            }
        }
        return java.util.Optional.empty();
    }

    @FXML
    private void retry() {
        if (retryAction != null && !busy) {
            retryAction.run();
        }
    }

    @FXML
    private void cancel() {
        if (current != Page.DONE) {
            String message = state.prepared()
                    ? "The server stays prepared. To continue later, start a new app and tick "
                    + "\"already prepared by TanoOps\" on the first page. Values you typed are forgotten."
                    : "Nothing on the server was changed. Values you typed are forgotten.";
            if (!ConfirmDialog.confirm(window(), "Leave the wizard?", message, "Leave")) {
                return;
            }
        }
        state.cancelWork();
        finish();
    }

    private void finish() {
        state.close();
        navigator.show(Navigator.Screen.DASHBOARD);
    }

    @FXML
    private void copyLog() {
        logArea.copyToClipboard();
    }

    private void refresh() {
        for (Page p : Page.values()) {
            StepState s = steps.get(p);
            Label label = stepLabels.get(p);
            label.setText(symbol(s) + "  " + p.title);
            label.getStyleClass().removeAll("step-todo", "step-current", "step-done", "step-failed", "step-skipped");
            label.getStyleClass().add("step-" + s.name().toLowerCase(java.util.Locale.ROOT));
        }
        backButton.setDisable(busy || previous().isEmpty());
        nextButton.setDisable(busy || !nextAllowed);
        nextButton.setText(current == Page.DONE ? "Finish" : "Next");
        retryButton.setVisible(retryAction != null && !busy);
        retryButton.setManaged(retryButton.isVisible());
        busyBox.setVisible(busy);
        busyBox.setManaged(busy);
    }

    private static String symbol(StepState s) {
        return switch (s) {
            case TODO -> "○";
            case CURRENT -> "●";
            case DONE -> "✓";
            case FAILED -> "✗";
            case SKIPPED -> "–";
        };
    }

    // ---- Wizard (for pages) ----

    @Override
    public AppContext context() {
        return context;
    }

    @Override
    public WizardState state() {
        return state;
    }

    @Override
    public Window window() {
        return pageHolder.getScene() == null ? null : pageHolder.getScene().getWindow();
    }

    @Override
    public void log(String line) {
        logArea.post(line);
    }

    @Override
    public void canNext(boolean allowed) {
        nextAllowed = allowed;
        refresh();
    }

    @Override
    public void retry(Runnable action) {
        retryAction = action;
        refresh();
    }

    @Override
    public void status(String message) {
        statusLabel.setText(message == null ? "" : message);
    }

    @Override
    public void fail(String message) {
        errorLabel.setText(message);
        steps.put(current, StepState.FAILED);
        refresh();
    }

    @Override
    public void skip(Page... skipped) {
        for (Page p : skipped) {
            steps.put(p, StepState.SKIPPED);
        }
        refresh();
    }

    @Override
    public <T> void run(String busyMessage, Callable<T> work, Consumer<T> onDone, Consumer<Throwable> onError) {
        Page page = current;
        busy = true;
        busyLabel.setText(busyMessage);
        errorLabel.setText("");
        logPane.setExpanded(true);
        if (steps.get(page) == StepState.FAILED) {
            steps.put(page, StepState.CURRENT);
        }
        refresh();
        context.executor().run(work, result -> {
            busy = false;
            refresh();
            onDone.accept(result);
            refresh();
        }, error -> {
            busy = false;
            refresh();
            if (onError != null) {
                onError.accept(error);
            } else {
                fail(Errors.describe(error));
            }
            refresh();
        });
    }
}
