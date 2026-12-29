package co.tano.tanoops.app;

import co.tano.tanoops.service.SignInService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

/**
 * Switches between screens.
 *
 * <p>A controller with a {@code (AppContext, Navigator)} constructor gets both; others are
 * created with their no-argument constructor. A controller that shows one thing (an app,
 * an environment) implements {@link Opens} and gets it from {@link #show(Screen, Object)}.
 */
public final class Navigator {

    public enum Screen {
        SIGN_IN("signin/SignInView.fxml"),
        DASHBOARD("dashboard/DashboardView.fxml"),
        APP_DETAIL("appdetail/AppDetailView.fxml"),
        WIZARD("wizard/WizardView.fxml"),
        LOGS("logs/LogsView.fxml"),
        DIAGNOSIS("diagnosis/DiagnosisView.fxml"),
        SETTINGS("settings/SettingsView.fxml");

        final String fxml;

        Screen(String fxml) {
            this.fxml = fxml;
        }
    }

    /** A screen that needs to be told what to show; called once, after {@code initialize}. */
    public interface Opens<T> {
        void open(T target);
    }

    private static final String UI_ROOT = "/co/tano/tanoops/ui/";

    private final Stage stage;
    private final AppContext context;

    public Navigator(Stage stage, AppContext context) {
        this.stage = stage;
        this.context = context;
    }

    public void show(Screen screen) {
        show(screen, null);
    }

    /** Shows {@code screen}; if its controller {@link Opens} something, hands it {@code target}. */
    @SuppressWarnings("unchecked")
    public void show(Screen screen, Object target) {
        try {
            FXMLLoader loader = new FXMLLoader(Navigator.class.getResource(UI_ROOT + screen.fxml));
            loader.setControllerFactory(this::createController);
            Parent root = loader.load();
            if (target != null && loader.getController() instanceof Opens<?> opens) {
                ((Opens<Object>) opens).open(target);
            }
            Scene scene = stage.getScene();
            if (scene == null) {
                scene = new Scene(root, 1100, 720);
                var css = Navigator.class.getResource("/css/tanoops.css");
                if (css != null) {
                    scene.getStylesheets().add(css.toExternalForm());
                }
                stage.setScene(scene);
            } else {
                scene.setRoot(root);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load screen " + screen, e);
        }
    }

    /** Called by the sign-in screen once GitHub sign-in succeeded. */
    public void signedIn(SignInService.Account account) {
        context.signedIn(account);
        show(Screen.DASHBOARD);
    }

    /** Called by Settings after signing out of GitHub. */
    public void signedOut() {
        context.signedIn(null);
        show(Screen.SIGN_IN);
    }

    private Object createController(Class<?> type) {
        try {
            try {
                Constructor<?> withContext = type.getDeclaredConstructor(AppContext.class, Navigator.class);
                return withContext.newInstance(context, this);
            } catch (NoSuchMethodException e) {
                return type.getDeclaredConstructor().newInstance();
            }
        } catch (ReflectiveOperationException e) {
            Throwable cause = e instanceof InvocationTargetException ite ? ite.getCause() : e;
            throw new IllegalStateException("Cannot create controller " + type.getName(), cause);
        }
    }
}
