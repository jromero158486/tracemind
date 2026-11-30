package dev.tracemind.console;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.function.Supplier;

final class Parallel implements AutoCloseable {
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    <T> Future<T> submit(Supplier<T> call) {
        return executor.submit(call::get);
    }

    <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static <T, R> List<R> map(List<T> items, Function<T, R> call) {
        try (Parallel tasks = new Parallel()) {
            List<Future<R>> futures = new ArrayList<>();
            for (T item : items) {
                futures.add(tasks.submit(() -> call.apply(item)));
            }
            List<R> results = new ArrayList<>();
            for (Future<R> future : futures) {
                results.add(tasks.await(future));
            }
            return results;
        }
    }

    @Override
    public void close() {
        executor.close();
    }
}
