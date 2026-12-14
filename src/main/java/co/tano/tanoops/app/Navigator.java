package co.tano.tanoops.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

/**
 * Switches between screens.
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

    private static final String UI_ROOT = "/co/tano/tanoops/ui/";

    private final Stage stage;
    private final AppContext context;

    public Navigator(Stage stage, AppContext context) {
        this.stage = stage;
        this.context = context;
    }

    public void show(Screen screen) {
        try {
            FXMLLoader loader = new FXMLLoader(Navigator.class.getResource(UI_ROOT + screen.fxml));
            Parent root = loader.load();
            // TODO hand `context` and `this` to the controller
            Scene scene = new Scene(root, 1100, 720);
            var css = Navigator.class.getResource("/css/tanoops.css");
            if (css != null) {
                scene.getStylesheets().add(css.toExternalForm());
            }
            stage.setScene(scene);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load screen " + screen, e);
        }
    }
}
