package co.tano.tanoops.ui.common;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.scene.control.ListView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;

/**
 * Fast log view that keeps only the newest lines.
 *
 * <p>{@link #post} may be called from any thread; lines are batched and shown on the
 * JavaFX thread at most once per pulse. The view is a virtualized {@link ListView}, so
 * thousands of lines stay cheap. Lines arrive already masked (see {@code SshConnection}).
 *
 * <p>A filter shows only the lines that contain some text (case ignored). While paused,
 * lines are still kept but the view stands still, so a line can be read and selected.
 */
public class LogArea {

    public static final int MAX_LINES = 5_000;

    private final Deque<String> lines = new ArrayDeque<>();
    private final ConcurrentLinkedQueue<String> pending = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private ListView<String> view;
    private String filter = "";
    private boolean paused;

    /** Appends a batch of lines, dropping the oldest beyond {@link #MAX_LINES}. JavaFX thread (or no view). */
    public void append(List<String> batch) {
        lines.addAll(batch);
        int dropped = 0;
        while (lines.size() > MAX_LINES) {
            lines.removeFirst();
            dropped++;
        }
        if (view != null && !paused) {
            if (!filter.isEmpty()) {
                refresh();
                return;
            }
            var items = view.getItems();
            if (dropped >= items.size()) {
                items.setAll(lines);
            } else {
                items.remove(0, dropped);
                items.addAll(batch.subList(Math.max(0, batch.size() - MAX_LINES), batch.size()));
            }
            view.scrollTo(items.size() - 1);
        }
    }

    /** Adds one line from any thread. */
    public void post(String line) {
        pending.add(line);
        if (flushScheduled.compareAndSet(false, true)) {
            Platform.runLater(this::flush);
        }
    }

    private void flush() {
        flushScheduled.set(false);
        List<String> batch = new ArrayList<>();
        for (String line; (line = pending.poll()) != null; ) {
            batch.add(line);
        }
        if (!batch.isEmpty()) {
            append(batch);
        }
    }

    /** Shows only lines containing {@code text} (case ignored); empty or null shows all. JavaFX thread. */
    public void setFilter(String text) {
        filter = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        refresh();
    }

    /** Stops (true) or restarts (false) updating the view; lines keep arriving. JavaFX thread. */
    public void setPaused(boolean paused) {
        this.paused = paused;
        if (!paused) {
            refresh();
        }
    }

    public boolean paused() {
        return paused;
    }

    /** The lines the view shows: all, or those matching the filter. */
    public List<String> visible() {
        if (filter.isEmpty()) {
            return List.copyOf(lines);
        }
        return lines.stream().filter(l -> l.toLowerCase(Locale.ROOT).contains(filter)).toList();
    }

    private void refresh() {
        if (view != null) {
            view.getItems().setAll(visible());
            view.scrollTo(view.getItems().size() - 1);
        }
    }

    public void clear() {
        lines.clear();
        if (view != null) {
            view.getItems().clear();
        }
    }

    public int size() {
        return lines.size();
    }

    /** Everything shown, one line each. */
    public String text() {
        return String.join("\n", lines);
    }

    /** Copies the lines shown (filtered, if a filter is set). */
    public void copyToClipboard() {
        ClipboardContent content = new ClipboardContent();
        content.putString(String.join("\n", visible()));
        Clipboard.getSystemClipboard().setContent(content);
    }

    /** The control (created on first use, on the JavaFX thread). */
    public ListView<String> view() {
        if (view == null) {
            view = new ListView<>();
            view.getStyleClass().add("log-area");
            view.setFocusTraversable(false);
            view.setPrefHeight(180);
            view.getItems().setAll(visible());
        }
        return view;
    }
}
