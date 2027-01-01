package io.earthplatform.geography.globe;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Two-generation concurrent cache that rotates {@code current -> previous} on overflow instead of
 * cliff-edge {@code clear()}, avoiding cold-cache thundering herds across worker pools. Also hosts
 * lock-free {@link #singleFlight} request coalescing for expensive spatial cache misses.
 */
public final class RotatingCache<K, V> {
    private volatile ConcurrentHashMap<K, V> current = new ConcurrentHashMap<>();
    private volatile ConcurrentHashMap<K, V> previous = new ConcurrentHashMap<>();
    private final int generationCap;

    /** {@code totalCap} is split across the two generations so steady-state memory stays bounded. */
    public RotatingCache(int totalCap) {
        this.generationCap = Math.max(16, totalCap / 2);
    }

    public V get(K key) {
        ConcurrentHashMap<K, V> cur = current;
        V value = cur.get(key);
        if (value != null) return value;
        value = previous.get(key);
        if (value != null) cur.putIfAbsent(key, value);
        return value;
    }

    public boolean containsKey(K key) {
        return current.containsKey(key) || previous.containsKey(key);
    }

    public V put(K key, V value) {
        return target().put(key, value);
    }

    public V putIfAbsent(K key, V value) {
        return target().putIfAbsent(key, value);
    }

    public void remove(K key) {
        current.remove(key);
        previous.remove(key);
    }

    public int size() { return current.size() + previous.size(); }

    public void clear() {
        synchronized (this) {
            current = new ConcurrentHashMap<>();
            previous = new ConcurrentHashMap<>();
        }
    }

    /** Drops the older generation under memory pressure, and rotates if current still exceeds the scaled cap. */
    public void shed() {
        int cap = Math.max(16, MemoryPressure.scaled(generationCap));
        if (previous.isEmpty() && current.size() <= cap) return;
        synchronized (this) {
            if (!previous.isEmpty()) previous = new ConcurrentHashMap<>();
            if (current.size() > cap) {
                previous = current;
                current = new ConcurrentHashMap<>();
            }
        }
    }

    private ConcurrentHashMap<K, V> target() {
        int cap = Math.max(16, MemoryPressure.scaled(generationCap));
        ConcurrentHashMap<K, V> cur = current;
        if (cur.size() >= cap) {
            synchronized (this) {
                if (current.size() >= cap) {
                    previous = current;
                    current = new ConcurrentHashMap<>();
                }
                cur = current;
            }
        }
        return cur;
    }

    /**
     * Coalesces concurrent misses for {@code key}: the first caller computes {@code supplier} outside any
     * map lock and publishes the result, while concurrent waiters block on its future instead of duplicating work.
     */
    public static <K, V> V singleFlight(ConcurrentHashMap<K, CompletableFuture<V>> inflight, K key, Supplier<V> supplier) {
        return flight(inflight, key, supplier, null, false);
    }

    /**
     * As {@link #singleFlight(ConcurrentHashMap, Object, Supplier)}; {@code beforeWaiting} runs on a caller that is about
     * to wait for another's unfinished flight, and on the server thread every few milliseconds while it waits; it may throw
     * instead of letting it wait on.
     */
    public static <K, V> V singleFlight(ConcurrentHashMap<K, CompletableFuture<V>> inflight, K key, Supplier<V> supplier,
            Runnable beforeWaiting) {
        return flight(inflight, key, supplier, beforeWaiting, false);
    }

    /** As {@link #singleFlight}, for work that downloads: those who wait for it are known to {@link DataWaits}. */
    public static <K, V> V singleDownload(ConcurrentHashMap<K, CompletableFuture<V>> inflight, K key, Supplier<V> supplier) {
        return flight(inflight, key, supplier, null, true);
    }

    private static <K, V> V flight(ConcurrentHashMap<K, CompletableFuture<V>> inflight, K key, Supplier<V> supplier,
            Runnable beforeWaiting, boolean data) {
        CompletableFuture<V> existing = inflight.get(key);
        if (existing != null) return join(existing, beforeWaiting, data);
        CompletableFuture<V> own = new CompletableFuture<>();
        existing = inflight.putIfAbsent(key, own);
        if (existing != null) return join(existing, beforeWaiting, data);
        try {
            V result = supplier.get();
            own.complete(result);
            return result;
        } catch (Throwable error) {
            own.completeExceptionally(error);
            throw error;
        } finally {
            inflight.remove(key, own);
        }
    }

    /** Milliseconds of a wait between one asking of {@code beforeWaiting} and the next. */
    private static final long ASK_AGAIN_MILLIS = 5;

    /** @param beforeWaiting null for none */
    private static <V> V join(CompletableFuture<V> future, Runnable beforeWaiting, boolean data) {
        boolean interrupted = false;
        try {
            if (beforeWaiting != null && !future.isDone()) beforeWaiting.run();
            // Only the server thread may have to let go of a wait: others sleep until the flight is done.
            while (beforeWaiting != null && !future.isDone() && "Server thread".equals(Thread.currentThread().getName())) {
                try { future.get(ASK_AGAIN_MILLIS, TimeUnit.MILLISECONDS); }
                catch (TimeoutException late) { beforeWaiting.run(); }
                catch (ExecutionException told) { /* Told below. */ }
                catch (InterruptedException stop) { interrupted = true; /* Told again below; the wait and the asking go on. */ }
            }
            return data ? DataWaits.join(future) : future.join();
        } catch (CompletionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error e) throw e;
            throw error;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
