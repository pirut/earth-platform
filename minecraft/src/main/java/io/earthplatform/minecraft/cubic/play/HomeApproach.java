package io.earthplatform.minecraft.cubic.play;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * Owned and polled by one server session. A slow peripheral tile must not keep the
 * player in the lobby. Only the survey of the actual landing can publish a result.
 * Workers return values, never writing back into the session or moving a player.
 */
final class HomeApproach implements AutoCloseable {
    record Spot(int[] column, int ground) {}
    private final ExecutorService workers = Executors.newFixedThreadPool(4,
            Thread.ofVirtual().name("Earth landing ", 0).factory());
    private final ExecutorService outskirts = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("Earth arrival surroundings").factory());
    private final Map<UUID, Future<Spot>> pending = new HashMap<>();
    private Future<?> warming;
    private Future<int[]> search;

    /** Called again after a failed survey. A still-running warmup belongs to the same home. */
    Future<int[]> start(Runnable warm, Supplier<int[]> survey, boolean overlap) {
        if (search != null && !search.isDone()) return search;
        if (overlap && (warming == null || warming.isDone())) warming = outskirts.submit(warm);
        search = workers.submit(() -> {
            if (!overlap) warm.run();
            return survey.get();
        });
        return search;
    }

    Future<Spot> scatter(UUID id, Supplier<Spot> find) {
        return pending.computeIfAbsent(id, ignored -> workers.submit(find::get));
    }

    Future<Spot> pending(UUID id) { return pending.get(id); }

    void forget(UUID id) {
        Future<Spot> job = pending.remove(id);
        if (job != null) job.cancel(true);
    }

    void reset() {
        if (warming != null) warming.cancel(true);
        if (search != null) search.cancel(true);
        warming = null;
        search = null;
        for (Future<Spot> job : pending.values()) job.cancel(true);
        pending.clear();
    }

    @Override public void close() {
        reset();
        outskirts.shutdownNow();
        workers.shutdownNow();
    }
}
