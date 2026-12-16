package io.earthplatform.minecraft.cubic.play.client;

import io.earthplatform.geography.globe.NamedThreads;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;

/** One screen/layer's bounded work. Closing detaches late completions, even if a source ignores interruption. */
final class GlobeTileQueue<T> implements AutoCloseable {
    record Result<T>(T value, boolean degraded) {}
    private record Entry<T>(T value, boolean degraded, long at) {}
    private static final long RETRY = TimeUnit.SECONDS.toNanos(30);
    private final LinkedHashMap<Long, Entry<T>> ready = new LinkedHashMap<>(256,.75f,true);
    private final LinkedHashMap<Long, Long> failed = new LinkedHashMap<>();
    private final LinkedHashSet<Long> queue = new LinkedHashSet<>();
    private final Set<Long> loading = new HashSet<>();
    private final ExecutorService workers;
    private final LongFunction<Result<T>> build;
    private final int concurrency, capacity;
    private final AtomicBoolean changed = new AtomicBoolean();
    private boolean closed;

    GlobeTileQueue(int concurrency, int capacity, LongFunction<Result<T>> build) {
        this.concurrency = concurrency;
        this.capacity = capacity;
        this.build = build;
        workers = Executors.newFixedThreadPool(concurrency, NamedThreads.daemon("earth-globe-tiles"));
    }

    synchronized T get(long key) {
        Entry<T> entry = ready.get(key);
        return entry == null ? null : entry.value;
    }

    synchronized java.util.Map<Long,T> snapshot() {
        var out = new java.util.HashMap<Long,T>();
        ready.forEach((key,entry) -> out.put(key,entry.value));
        return out;
    }

    synchronized void want(Iterable<Long> keys) {
        if (closed) return;
        long now = System.nanoTime();
        failed.values().removeIf(at -> now-at >= RETRY);
        ready.values().removeIf(e -> e.degraded && now-e.at >= RETRY);
        queue.clear();
        int count = 0;
        for (long key : keys) {
            if (count++ == capacity) break;
            if (ready.get(key) == null && !loading.contains(key) && !failed.containsKey(key)) queue.add(key);
        }
        drain();
    }

    synchronized int pending() { return loading.size()+queue.size(); }
    synchronized boolean unreachable() {
        return !failed.isEmpty() || ready.values().stream().anyMatch(Entry::degraded);
    }
    boolean takeChanged() {
        if (changed.getAndSet(false)) return true;
        synchronized (this) {
            long now = System.nanoTime();
            return failed.values().stream().anyMatch(at -> now-at >= RETRY)
                    || ready.values().stream().anyMatch(e -> e.degraded && now-e.at >= RETRY);
        }
    }

    private void drain() {
        while (loading.size() < concurrency && !queue.isEmpty()) {
            long key = queue.removeFirst();
            loading.add(key);
            workers.execute(() -> {
                Result<T> result = null;
                try { result = build.apply(key); }
                catch (RuntimeException unavailable) { /* A later request retries; keep the overview usable. */ }
                synchronized (GlobeTileQueue.this) {
                    loading.remove(key);
                    if (closed) return;
                    if (result == null || result.value == null) {
                        failed.put(key,System.nanoTime());
                        while (failed.size()>capacity) failed.pollFirstEntry();
                    } else {
                        ready.put(key,new Entry<>(result.value,result.degraded,System.nanoTime()));
                        while (ready.size()>capacity) ready.pollFirstEntry();
                    }
                    changed.set(true);
                    drain();
                }
            });
        }
    }

    @Override public synchronized void close() {
        closed = true;
        queue.clear();
        ready.clear();
        failed.clear();
        loading.clear();
        workers.shutdownNow();
    }
}
