package co.tano.tanoops.app;

import javafx.application.Application;

/**
 * Starts TanoOps from the installers.
 *
 * <p>JavaFX is on the class path there, not the module path, and the Java launcher refuses
 * a main class that extends {@link Application} in that case; this class does not.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        Application.launch(TanoOpsApp.class, args);
    }
}
