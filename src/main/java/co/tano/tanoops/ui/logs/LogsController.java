package co.tano.tanoops.ui.logs;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.service.LogService;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.Format;
import co.tano.tanoops.ui.common.LogArea;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

/**
 * Live container and deploy logs: filter, pause, copy.
 *
 * <p>Opened with an app and environment. Lines arrive masked; only the newest
 * {@link LogArea#MAX_LINES} are kept.
 */
public class LogsController implements Navigator.Opens<LogsController.Target> {

    /** Which app's logs to show, starting with environment {@code env}. */
    public record Target(String app, String env) {
    }

    /** One choice of what to follow: all containers, one service, or the deploy log. */
    record SourceChoice(String label, LogService.Source source, String service) {
        static final SourceChoice ALL = new SourceChoice("All containers", LogService.Source.CONTAINERS, null);
        static final SourceChoice DEPLOY = new SourceChoice("Deploy log", LogService.Source.DEPLOY, null);
    }

    private final AppContext context;
    private final Navigator navigator;
    private final LogArea log = new LogArea();
    private LocalRegistry.Entry entry;
    /** The stream being shown; read by the stream threads to drop lines of replaced streams. */
    private volatile LogService.Stream stream;
    /** Ignores changes made by the screen itself while it fills the choice boxes. */
    private boolean filling;

    @FXML private Label title;
    @FXML private Label status;
    @FXML private ChoiceBox<Environment> envChoice;
    @FXML private ChoiceBox<SourceChoice> sourceChoice;
    @FXML private TextField filter;
    @FXML private ToggleButton pause;
    @FXML private VBox logBox;

    public LogsController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        var view = log.view();
        view.setMaxHeight(Double.MAX_VALUE);
        VBox.setVgrow(view, Priority.ALWAYS);
        logBox.getChildren().add(view);
        envChoice.setConverter(converter(env -> Format.envName(env.name())));
        sourceChoice.setConverter(converter(SourceChoice::label));
        envChoice.valueProperty().addListener((obs, old, env) -> {
            if (!filling && env != null) {
                loadServices(env);
            }
        });
        sourceChoice.valueProperty().addListener((obs, old, choice) -> {
            if (!filling && choice != null) {
                start();
            }
        });
        filter.textProperty().addListener((obs, old, text) -> log.setFilter(text));
        pause.selectedProperty().addListener((obs, old, paused) -> {
            log.setPaused(paused);
            pause.setText(paused ? "Resume" : "Pause");
        });
        logBox.sceneProperty().addListener((obs, old, scene) -> {
            if (scene == null) {
                stop();
            }
        });
    }

    @Override
    public void open(Target target) {
        title.setText("Logs · " + target.app());
        status.setText("Loading…");
        context.executor().run(() -> context.apps().app(target.app())
                .orElseThrow(() -> new IOException(target.app() + " is not on this computer any more.")), e -> {
                    entry = e;
                    Environment first = e.app().environment(target.env())
                            .orElse(e.app().environments().getFirst());
                    filling = true;
                    envChoice.getItems().setAll(e.app().environments());
                    envChoice.setValue(first);
                    filling = false;
                    loadServices(first);
                }, error -> status.setText(Errors.describe(error)));
    }

    /** Lists the environment's containers, then follows all of them. */
    private void loadServices(Environment env) {
        stop();
        filling = true;
        sourceChoice.getItems().setAll(SourceChoice.ALL, SourceChoice.DEPLOY);
        sourceChoice.setValue(SourceChoice.ALL);
        filling = false;
        start();
        LocalRegistry.Entry e = entry;
        context.executor().run(() -> context.logs().services(e, env), services -> {
            if (envChoice.getValue() != env) {
                return;
            }
            List<SourceChoice> choices = new ArrayList<>(List.of(SourceChoice.ALL));
            for (String s : services) {
                choices.add(new SourceChoice("Container " + s, LogService.Source.CONTAINERS, s));
            }
            choices.add(SourceChoice.DEPLOY);
            SourceChoice current = sourceChoice.getValue();
            filling = true;
            sourceChoice.getItems().setAll(choices);
            sourceChoice.setValue(current);
            filling = false;
        }, error -> { /* keep "All containers" and "Deploy log"; the stream reports the problem */ });
    }

    private void start() {
        stop();
        Environment env = envChoice.getValue();
        SourceChoice choice = sourceChoice.getValue();
        if (entry == null || env == null || choice == null) {
            return;
        }
        log.clear();
        status.setText("Following " + choice.label().toLowerCase(Locale.ROOT) + " of "
                + Format.envName(env.name()) + "…");
        LogService.Stream[] mine = new LogService.Stream[1];
        mine[0] = context.logs().follow(entry, env, choice.source(), choice.service(), line -> {
                    if (stream == mine[0]) {
                        log.post(line);
                    }
                },
                error -> Platform.runLater(() -> {
                    if (stream != mine[0]) {
                        return; // an older stream that was replaced
                    }
                    stream = null;
                    status.setText(error == null ? "The log ended." : "The log stopped: " + Errors.describe(error));
                }));
        stream = mine[0];
    }

    private void stop() {
        if (stream != null) {
            LogService.Stream s = stream;
            stream = null;
            s.stop();
        }
    }

    @FXML
    private void restart() {
        start();
    }

    @FXML
    private void copy() {
        log.copyToClipboard();
        status.setText("Copied " + log.visible().size() + " lines.");
    }

    @FXML
    private void clear() {
        log.clear();
    }

    @FXML
    private void back() {
        stop();
        if (entry != null) {
            navigator.show(Navigator.Screen.APP_DETAIL, entry.app().name());
        } else {
            navigator.show(Navigator.Screen.DASHBOARD);
        }
    }

    private static <T> StringConverter<T> converter(Function<T, String> text) {
        return new StringConverter<>() {
            @Override
            public String toString(T value) {
                return value == null ? "" : text.apply(value);
            }

            @Override
            public T fromString(String s) {
                return null;
            }
        };
    }
}
