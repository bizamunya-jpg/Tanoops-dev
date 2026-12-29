package co.tano.tanoops.ui.wizard;

import co.tano.tanoops.app.AppContext;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.stage.Window;

/**
 * What the wizard shell offers its pages. Everything except {@link #log} runs on the
 * JavaFX thread.
 */
interface Wizard {

    AppContext context();

    WizardState state();

    Window window();

    /** Adds a line to the live log; any thread. */
    void log(String line);

    void canNext(boolean allowed);

    /** Shows Retry with this action; null hides it. */
    void retry(Runnable action);

    /** A plain status line under the page; null clears it. */
    void status(String message);

    /** Shows the error and marks the current step ✗. */
    void fail(String message);

    /** Marks pages as skipped (✓ not needed), e.g. Check and Prepare for a prepared server. */
    void skip(Page... pages);

    /** Moves to the next page as if Next had been pressed and accepted. */
    void advance();

    /**
     * Runs {@code work} in the background with a spinner and the navigation disabled.
     *
     * @param onError null: show the error with {@link #fail}
     */
    <T> void run(String busyMessage, Callable<T> work, Consumer<T> onDone, Consumer<Throwable> onError);
}
