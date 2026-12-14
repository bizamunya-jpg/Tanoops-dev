package co.tano.tanoops.ui.common;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Fast log view that keeps only the newest lines.
 */
public class LogArea {

    public static final int MAX_LINES = 5_000;

    private final Deque<String> lines = new ArrayDeque<>();

    /** Appends a batch of lines, dropping the oldest beyond {@link #MAX_LINES}. */
    public void append(List<String> batch) {
        lines.addAll(batch);
        while (lines.size() > MAX_LINES) {
            lines.removeFirst();
        }
        // TODO push to the visible control on the JavaFX thread
    }

    public int size() {
        return lines.size();
    }
}
