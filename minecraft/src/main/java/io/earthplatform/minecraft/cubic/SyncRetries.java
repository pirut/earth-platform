package io.earthplatform.minecraft.cubic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * More tries for cubes a synchronous load ({@link ServerCubeWorld#loadNow}) could not have at once because their
 * generator only asked to be asked again ({@link io.earthplatform.minecraft.cubic.gen.CubeGenerator#askAgain}). Without them an edit past the loaded cubes is
 * lost without a word, though what it waited for comes a moment later.
 *
 * <p>The server thread waits for this, so it is bounded: at most {@link #TRIES} tries of a cube, and {@link #LIMIT_NANOS}
 * for all tries and the pauses between them, after which no try starts. Loads that follow one another (a large edit)
 * share that second, which fills up again at a tenth of the time that passes, and a load nested in another's pause ends
 * with the outer one. Nothing is tried again once the world closes. Owner thread only.
 */
final class SyncRetries {
    /** Most tries of one cube, the load's own first one included. */
    static final int TRIES = 20;
    /** The longest the owner thread is held by more tries. */
    static final long LIMIT_NANOS = TimeUnit.SECONDS.toNanos(1);
    /** The allowance fills by one nanosecond in this many. */
    static final int REFILL = 10;
    /** With less than this left of the allowance, nothing is tried again: it would be over before a pause had helped. */
    static final long LEAST_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    /** One line in the log this often at most. */
    static final long LOG_EVERY_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final int[] PAUSES_MILLIS = {5, 10, 20, 40, 50};
    /** Cubes named in one line. */
    private static final int NAMED = 8;

    /** What the tries need of the world whose cubes they are. */
    interface Host<R> {
        /** Whether the world is closing, or the server stopping: nothing is tried again, and no wait goes on. */
        boolean stopped();
        /** Runs the server's own tasks until {@code done} or {@link #stopped}. */
        void await(BooleanSupplier done);
        boolean loaded(long key);
        /** Makes a cube once more, here or on a thread of its own; null when there is nothing to try (it was taken back). */
        @Nullable CompletableFuture<R> attempt(long key);
        /** An attempt is over, or given up while it still runs: what it gives after that is never used. */
        void ended(long key, CompletableFuture<R> attempt);
        /** What a try came to, when that was only to be asked again. */
        @Nullable Throwable askedAgain(R result);
        /** Takes any other result, as a load without more tries does. */
        void adopt(long key, R result);
        /** The last try's result, for a cube given up. Told in the log already. */
        void gaveUp(long key, R result);
    }

    private final LongSupplier clock;
    private final Consumer<String> log;
    private long allowance = LIMIT_NANOS;
    private long filled;
    /** Loads under way, one in another's pause; the outermost one's limit holds for all. */
    private int depth;
    private long deadline;
    private boolean logged;
    private long lastLog;
    private int untold;

    SyncRetries(LongSupplier clock, Consumer<String> log) {
        this.clock = clock;
        this.log = log;
        this.filled = clock.getAsLong();
    }

    /** The failure of a chain that {@code asks} claims, or null. */
    @Nullable static Throwable find(@Nullable Throwable failure, Predicate<Throwable> asks) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cur = failure; cur != null && seen.add(cur); cur = cur.getCause()) if (asks.test(cur)) return cur;
        return null;
    }

    /** Tries cubes again, given with what their first try came to. Every one is adopted, given up, or dropped as the world closes. */
    <R> void run(Map<Long, R> asked, Host<R> host) {
        Map<Long, R> left = new LinkedHashMap<>(asked);
        long began = clock.getAsLong();
        if (depth == 0) {
            allowance = Math.min(LIMIT_NANOS, allowance + Math.max(0, began - filled) / REFILL);
            deadline = began + (allowance < LEAST_NANOS ? 0 : allowance);
        }
        depth++;
        int tries = 1;
        try {
            while (!left.isEmpty() && tries < TRIES && !over()) {
                long pause = TimeUnit.MILLISECONDS.toNanos(PAUSES_MILLIS[Math.min(tries, PAUSES_MILLIS.length) - 1]), from = clock.getAsLong();
                host.await(() -> over() || clock.getAsLong() - from >= pause);
                if (host.stopped()) return;
                if (over()) break;
                tries++;
                round(left, host);
                if (host.stopped()) return;
            }
            // Loaded by a task that ran meanwhile, or by a worker.
            left.keySet().removeIf(host::loaded);
            if (left.isEmpty()) return;
            tell(left, host, tries, clock.getAsLong() - began);
            left.forEach(host::gaveUp);
        } finally {
            if (--depth == 0) {
                filled = clock.getAsLong();
                allowance = Math.max(0, allowance - (filled - began));
            }
        }
    }

    private boolean over() { return clock.getAsLong() - deadline >= 0; }

    private <R> void round(Map<Long, R> left, Host<R> host) {
        Map<Long, CompletableFuture<R>> round = new LinkedHashMap<>();
        try {
            for (Long key : new ArrayList<>(left.keySet())) {
                if (host.loaded(key)) { left.remove(key); continue; }
                // An attempt made here and now takes its time too.
                if (over()) break;
                CompletableFuture<R> attempt = host.attempt(key);
                if (attempt == null) left.remove(key);
                else round.put(key, attempt);
            }
            CompletableFuture<Void> all = CompletableFuture.allOf(round.values().toArray(new CompletableFuture<?>[0]));
            if (!all.isDone()) host.await(() -> all.isDone() || over());
        } finally {
            round.forEach(host::ended);
        }
        if (host.stopped()) return;
        round.forEach((key, attempt) -> {
            if (!attempt.isDone()) return; // given up with the answer before it
            R result = attempt.isCompletedExceptionally() ? null : attempt.getNow(null);
            if (result != null && !host.loaded(key) && host.askedAgain(result) != null) { left.put(key, result); return; }
            left.remove(key);
            if (result != null && !host.loaded(key)) host.adopt(key, result);
        });
    }

    private <R> void tell(Map<Long, R> left, Host<R> host, int tries, long took) {
        long now = clock.getAsLong();
        if (logged && now - lastLog < LOG_EVERY_NANOS) { untold += left.size(); return; }
        logged = true;
        lastLog = now;
        List<String> names = new ArrayList<>();
        for (long key : left.keySet()) if (names.size() < NAMED) names.add(CubeKey.toString(key));
        int more = left.size() - names.size();
        log.accept("Could not load " + (left.size() == 1 ? "cube " : left.size() + " cubes ") + String.join("; ", names) + (more > 0 ? " and " + more + " more" : "")
                + " at once: the data was still on its way after " + tries + (tries == 1 ? " try" : " tries") + " in " + TimeUnit.NANOSECONDS.toMillis(took)
                + " ms, so what was to be changed there is not (" + host.askedAgain(left.values().iterator().next()) + ")"
                + (untold > 0 ? "; " + untold + " more since the last such line" : ""));
        untold = 0;
    }
}
