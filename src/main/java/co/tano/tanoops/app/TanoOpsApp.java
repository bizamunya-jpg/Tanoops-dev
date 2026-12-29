package co.tano.tanoops.app;

import javafx.application.Application;
import javafx.scene.image.Image;
import javafx.stage.Stage;

/**
 * JavaFX entry point; opens the sign-in screen.
 */
public final class TanoOpsApp extends Application {

    /**
     * Sign-in is off for now (no GitHub OAuth client ID yet): the app opens on the dashboard.
     * Set to true, or run with {@code -Dtanoops.signin=true}, to turn it back on.
     */
    static final boolean SIGN_IN_ENABLED = false;

    private AppContext context;

    /** Whether TanoOps opens on the sign-in screen (which also asks for the master password). */
    public static boolean signInEnabled() {
        return SIGN_IN_ENABLED || Boolean.getBoolean("tanoops.signin");
    }

    @Override
    public void start(Stage stage) {
        context = new AppContext(getHostServices());
        Navigator navigator = new Navigator(stage, context);
        stage.setTitle("TanoOps");
        for (int size : new int[] {16, 32, 64, 128, 256}) {
            var icon = TanoOpsApp.class.getResource("/icons/tanoops-" + size + ".png");
            if (icon != null) {
                stage.getIcons().add(new Image(icon.toExternalForm()));
            }
        }
        stage.setMinWidth(800);
        stage.setMinHeight(560);
        navigator.show(signInEnabled() ? Navigator.Screen.SIGN_IN : Navigator.Screen.DASHBOARD);
        stage.show();
    }

    @Override
    public void stop() {
        if (context != null) {
            context.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
