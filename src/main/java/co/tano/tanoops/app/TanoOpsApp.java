package co.tano.tanoops.app;

import javafx.application.Application;
import javafx.stage.Stage;

/**
 * JavaFX entry point; opens the sign-in screen.
 */
public final class TanoOpsApp extends Application {

    @Override
    public void start(Stage stage) {
        AppContext context = new AppContext();
        Navigator navigator = new Navigator(stage, context);
        stage.setTitle("TanoOps");
        navigator.show(Navigator.Screen.SIGN_IN);
        stage.show();
    }

    @Override
    public void stop() {
        // TODO close services (background executor, SSH pool) via AppContext
    }

    public static void main(String[] args) {
        launch(args);
    }
}
