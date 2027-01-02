package io.earthplatform.minecraft.cubic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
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
 * for all tries and the pauses between them, after which no try starts. Loads that follow one another (a large edit),
 * in whichever of a server's worlds, share that second ({@link Allowance}), which fills up again at a tenth of the time
 * that passes, and a load nested in another's pause ends with the outer one. A cube that an outer load is after, from its
 * first wait on ({@link #own}), is given up, and told of, by that one alone. Nothing is tried again once the world closes. Owner thread only.
 */
final class SyncRetries<R> {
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
        /** Waits until {@code done} or {@link #stopped}. */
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

    /** What the worlds of one server share: the time there is for more tries, and when the log last had a line of them. */
    static final class Allowance {
        private static final Map<Object, Allowance> SERVERS = new WeakHashMap<>();
        private final LongSupplier clock;
        private final Consumer<String> log;
        private long left = LIMIT_NANOS;
        private long filled;
        /** Loads under way, one in another's pause; the outermost one's limit holds for all. */
        private int depth;
        private long deadline;
        private boolean logged;
        private long lastLog;
        private int untold;

        Allowance(LongSupplier clock, Consumer<String> log) {
            this.clock = clock;
            this.log = log;
            this.filled = clock.getAsLong();
        }

        /** The one all worlds of a server share. */
        static Allowance of(Object server, Consumer<String> log) {
            synchronized (SERVERS) { return SERVERS.computeIfAbsent(server, first -> new Allowance(System::nanoTime, log)); }
        }

        private boolean over() { return clock.getAsLong() - deadline >= 0; }
    }

    private final Allowance time;
    private final LongSupplier clock;
    private final Host<R> host;
    /** The cubes a load of this world is after: the outermost load that wants one has it. */
    private final Set<Long> owned = new HashSet<>();
    /** What the last try of each came to, for those that are being tried again. */
    private final Map<Long, R> trying = new HashMap<>();
    /** Those of them that a last answer was taken for, by their own load or one nested in its waits. */
    private final Set<Long> settled = new HashSet<>();

    SyncRetries(Allowance time, Host<R> host) {
        this.time = time;
        this.clock = time.clock;
        this.host = host;
    }

    /** What the last try of a cube came to that a load this one is nested in is trying; null for any other cube. */
    @Nullable R lastTry(long key) { return trying.get(key); }

    /**
     * Before a load waits for cubes the first time: those of them that are its own from now on, until it gives them back
     * ({@link #release}). The others an outer load is after.
     */
    Set<Long> own(Iterable<Long> keys) {
        Set<Long> own = new HashSet<>();
        for (Long key : keys) if (owned.add(key)) own.add(key);
        return own;
    }

    void release(Set<Long> own) {
        owned.removeAll(own);
        trying.keySet().removeAll(own);
        settled.removeAll(own);
    }

    /** Whether the caller is the first to take a last answer for a cube that is owned: one is taken, and its failure counted, once. */
    boolean settle(long key) { return settled.add(key); }

    /** The failure of a chain that {@code asks} claims, or null. */
    @Nullable static Throwable find(@Nullable Throwable failure, Predicate<Throwable> asks) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cur = failure; cur != null && seen.add(cur); cur = cur.getCause()) if (asks.test(cur)) return cur;
        return null;
    }

    /** As {@link #run(Map, Set)}, for a load that did not wait for its first try and so owns nothing yet. */
    void run(Map<Long, R> asked) {
        Set<Long> own = own(asked.keySet());
        try { run(asked, own); }
        finally { release(own); }
    }

    /**
     * Tries cubes again, given with what their first try came to. Every one is adopted, given up, or dropped as the world closes.
     *
     * @param own those the calling load owns: the others are not its to give up
     */
    void run(Map<Long, R> asked, Set<Long> own) {
        Map<Long, R> left = new LinkedHashMap<>(asked);
        long began = clock.getAsLong();
        if (time.depth == 0) {
            time.left = Math.min(LIMIT_NANOS, time.left + Math.max(0, began - time.filled) / REFILL);
            time.deadline = began + (time.left < LEAST_NANOS ? 0 : time.left);
        }
        time.depth++;
        left.forEach(trying::putIfAbsent);
        int tries = 1;
        try {
            while (!left.isEmpty() && tries < TRIES && !time.over()) {
                long pause = TimeUnit.MILLISECONDS.toNanos(PAUSES_MILLIS[Math.min(tries, PAUSES_MILLIS.length) - 1]), from = clock.getAsLong();
                host.await(() -> time.over() || clock.getAsLong() - from >= pause);
                if (host.stopped()) return;
                if (time.over()) break;
                tries++;
                round(left);
                if (host.stopped()) return;
            }
            // Loaded by a task that ran meanwhile, or by a worker.
            left.keySet().removeIf(this::over);
            // One that an outer load tries too is that one's to give up.
            left.keySet().retainAll(own);
            if (left.isEmpty()) return;
            tell(left, tries, clock.getAsLong() - began);
            left.forEach(host::gaveUp);
        } finally {
            if (--time.depth == 0) {
                time.filled = clock.getAsLong();
                time.left = Math.max(0, time.left - (time.filled - began));
            }
        }
    }

    /** Whether there is nothing left to do for a cube. */
    private boolean over(long key) { return host.loaded(key) || settled.contains(key); }

    private void round(Map<Long, R> left) {
        Map<Long, CompletableFuture<R>> round = new LinkedHashMap<>();
        try {
            for (Long key : new ArrayList<>(left.keySet())) {
                if (over(key)) { left.remove(key); continue; }
                // An attempt made here and now takes its time too.
                if (time.over()) break;
                CompletableFuture<R> attempt = host.attempt(key);
                if (attempt == null) left.remove(key);
                else round.put(key, attempt);
            }
            CompletableFuture<Void> all = CompletableFuture.allOf(round.values().toArray(new CompletableFuture<?>[0]));
            if (!all.isDone()) host.await(() -> all.isDone() || time.over());
        } finally {
            round.forEach(host::ended);
        }
        if (host.stopped()) return;
        round.forEach((key, attempt) -> {
            if (!attempt.isDone()) return; // given up with the answer before it
            R result = attempt.isCompletedExceptionally() ? null : attempt.getNow(null);
            if (result != null && !over(key) && host.askedAgain(result) != null) {
                left.put(key, result);
                trying.put(key, result);
                return;
            }
            left.remove(key);
            if (result == null || over(key)) return;
            settled.add(key);
            host.adopt(key, result);
        });
    }

    private void tell(Map<Long, R> left, int tries, long took) {
        long now = clock.getAsLong();
        if (time.logged && now - time.lastLog < LOG_EVERY_NANOS) { time.untold += left.size(); return; }
        time.logged = true;
        time.lastLog = now;
        List<String> names = new ArrayList<>();
        for (long key : left.keySet()) if (names.size() < NAMED) names.add(CubeKey.toString(key));
        int more = left.size() - names.size();
        time.log.accept("Could not load " + (left.size() == 1 ? "cube " : left.size() + " cubes ") + String.join("; ", names) + (more > 0 ? " and " + more + " more" : "")
                + " at once: the data was still on its way after " + tries + (tries == 1 ? " try" : " tries") + " in " + TimeUnit.NANOSECONDS.toMillis(took)
                + " ms, so what was to be changed there is not (" + host.askedAgain(left.values().iterator().next()) + ")"
                + (time.untold > 0 ? "; " + time.untold + " more since the last such line" : ""));
        time.untold = 0;
    }
}
