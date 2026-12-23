package com.codyedwin.hubvault.core.chunk;

import java.io.Closeable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Runs a chunk loader ahead of the consumer with a strict bound on how many
 * chunks are in flight or buffered ({@code lookahead + 1}). Results are handed
 * out in index order. Failed loads surface on {@link #next()} in order.
 */
public final class BoundedPrefetch<T> implements Closeable {
    public interface Loader<T> {
        T load(int index) throws Exception;
    }

    private final Loader<T> loader;
    private final ExecutorService executor;
    private final ArrayDeque<Future<T>> pending = new ArrayDeque<>();
    private final int chunkCount;
    private final int maxInFlight;
    private int nextToSubmit;
    private int nextToReturn;
    private Future<T> current;
    private boolean closed;

    /**
     * @param chunkCount number of chunks to load
     * @param lookahead  chunks to prefetch ahead of the consumer; clamped to 0..2
     * @param loader     called on worker thread; may block on network
     */
    public BoundedPrefetch(int chunkCount, int lookahead, Loader<T> loader) {
        if (chunkCount < 0) {
            throw new IllegalArgumentException("chunkCount must not be negative");
        }
        if (loader == null) {
            throw new IllegalArgumentException("Loader is required");
        }
        this.chunkCount = chunkCount;
        this.loader = loader;
        final int ahead = Math.max(0, Math.min(2, lookahead));
        this.maxInFlight = ahead + 1;
        final int[] threadNo = {0};
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable,
                    "hubvault-prefetch-" + (threadNo[0]++));
            t.setDaemon(true);
            return t;
        };
        this.executor = Executors.newFixedThreadPool(Math.min(maxInFlight, 3), factory);
    }

    public int maxInFlight() {
        return maxInFlight;
    }

    public boolean hasNext() {
        return !closed && nextToReturn < chunkCount;
    }

    /**
     * Returns the next chunk in order, blocking for its load.
     *
     * @throws Exception the loader's exception (checked or unchecked) for this chunk
     */
    public T next() throws Exception {
        if (!hasNext()) {
            throw new IllegalStateException("No more chunks");
        }
        // Keep at most maxInFlight tasks submitted beyond the returned index.
        while (nextToSubmit < chunkCount && pending.size() < maxInFlight) {
            final int index = nextToSubmit++;
            pending.addLast(executor.submit(() -> loader.load(index)));
        }
        Future<T> future = pending.pollFirst();
        nextToReturn++;
        current = future;
        try {
            return future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new RuntimeException(cause);
        } finally {
            current = null;
        }
    }

    /** Number of submitted but not yet returned chunks (for tests). */
    int bufferedCount() {
        return pending.size();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (current != null) {
            current.cancel(true);
        }
        List<Future<T>> toCancel = new ArrayList<>(pending);
        pending.clear();
        for (Future<T> f : toCancel) {
            f.cancel(true);
        }
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
