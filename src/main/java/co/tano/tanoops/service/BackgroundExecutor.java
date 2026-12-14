package co.tano.tanoops.service;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javafx.application.Platform;

/**
 * Runs work in the background and reports progress and results to the UI thread.
 */
public final class BackgroundExecutor implements AutoCloseable {

    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    /** Runs {@code work} off the JavaFX thread; {@code onDone} / {@code onError} run on it. */
    public <T> CompletableFuture<T> run(Callable<T> work, Consumer<T> onDone, Consumer<Throwable> onError) {
        CompletableFuture<T> future = CompletableFuture.supplyAsync(() -> {
            try {
                return work.call();
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, pool);
        future.whenComplete((result, error) -> Platform.runLater(() -> {
            if (error != null) {
                onError.accept(error instanceof CompletionException ? error.getCause() : error);
            } else {
                onDone.accept(result);
            }
        }));
        return future;
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
