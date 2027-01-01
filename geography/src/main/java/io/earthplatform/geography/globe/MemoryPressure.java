package io.earthplatform.geography.globe;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;

/**
 * Whether Java is close to running out of memory, so Earth's caches and background work can make
 * room before the game dies. Earth sizes its caches and its far terrain threads by the memory and
 * processors it is given, as if it had them to itself; in a big mod pack the other mods hold much
 * of that memory, and arriving somewhere new (dozens of megabytes of map data decoded at once on
 * every core) then filled a 4 GB game until it exited with no crash report.
 *
 * <p>Two signals, because a heap that is about to collect looks full and a heap that is still full
 * after it collected does not. {@link #tight()} is the first: less than {@link #reserve(long)} free,
 * counting garbage not yet collected. New downloads, decodes and far columns wait while it is, so a
 * burst spends that reserve on what is already in flight instead of starting more. It is not by
 * itself a reason to forget cached map data; a young collection often clears it.
 *
 * <p>The second is {@link #high()}, being careful: the caches keep a quarter of their entries (see
 * {@link #scaled}) and far terrain makes fewer columns at once, and they are trimmed then rather than
 * whenever they next gain an entry. That costs little, so signs that may be mistaken are enough for it,
 * and nobody is told. But a full heap is none of them by itself: while a new place is made, garbage fills a 4 GB
 * heap every few seconds. It is one once nothing has shown for {@link #FULL_NANOS} that much of it is garbage
 * (less than {@link #LOW} in use). A heap that fills with things in use cannot wait for that: collections that take hardly
 * anything away while the heap climbs to its last reserve are a reason at once (see {@link LiveClimb}). Being careful lasts
 * at least {@link #HOLD_NANOS}, as the room its own trimming makes does not show that memory is plentiful.
 *
 * <p>The log and the player are told that memory is short only when it is known what is really in use:
 * by what a collection of the whole heap left, or by what is left once G1 has looked for garbage and
 * taken it away. See {@link Judge}.
 */
public final class MemoryPressure {
    /** Share of the most memory, held in the long-lived heap, that counts as running short. */
    static final double HIGH = 0.80;
    /** Share under which memory may count as plentiful again. */
    static final double LOW = 0.65;
    /** Share of their usual entries the in-memory caches keep while memory is short. */
    static final double SHORT_SHARE = 0.25;
    /**
     * How long being careful lasts after the last sign of too little memory, however little is in use then: trimming the caches
     * makes that room itself, and they would fill it again.
     */
    static final long HOLD_NANOS = 30_000_000_000L;
    /**
     * How long, and through how many collections, less than {@link #LOW} must not have been seen for a full heap to be a reason
     * to be careful. In a flight round five cities with 4 GB, garbage alone filled it every 4 to 9 seconds.
     */
    static final long FULL_NANOS = 10_000_000_000L;
    static final int FULL_COLLECTIONS = 4;
    /**
     * Young collections in a row that must have left more than the one before for a climb to count as things in use, the share
     * of the heap that is more, and the share of what was new that they must have kept. See {@link LiveClimb}.
     */
    static final int CLIMBS = 3;
    static final double CLIMB_SHARE = 0.02, CLIMB_KEPT = 0.75;
    private static final long LOOK_MS = 500;
    /**
     * Looks in a row above {@link #HIGH} that are a reason to be careful where Java does not tell of the collections: a
     * second, past one late collection.
     */
    static final int LOOKS_HIGH = 2;
    /** Pauses of G1's concurrent collector in one search for garbage in the long-lived heap: remark and cleanup. */
    static final int PAUSES_A_SEARCH = 2;
    /** How long after such a search G1 may take to clear what it found; with most of it in use it hardly collects any more. */
    static final long CLEAR_NANOS = 10_000_000_000L;
    /** How long the long-lived heap may stay above {@link #HIGH} without a whole search: G1 need not start one. */
    static final long SEARCH_NANOS = 30_000_000_000L;
    /** Collections without which {@link #SEARCH_NANOS} says nothing: G1 starts a search only at one, and with none nothing is allocated either. */
    static final int COLLECTIONS_TO_SEARCH = 4;
    /** Collections without which {@link #CLEAR_NANOS} says nothing. */
    static final int COLLECTIONS_CLEARING = 3;
    /** Collections G1 spreads the taking away of what it found over (its {@code G1MixedGCCountTarget}). */
    static final int COLLECTIONS_TO_CLEAR = 8;
    /** Share of the heap that a collection must have taken away to show that there is still garbage to take. */
    static final double STILL_CLEARING = 0.02;
    /**
     * Heavy pieces of work (a far column, a tile decode) that may run at once while {@link #tight()}.
     * Enough for a task and the child task it is waiting on, not for every core at once.
     */
    static final int HEAVY_WHEN_TIGHT = 4;
    /** After this, one more heavy piece starts every {@link #DRIP_NANOS} so a stuck reading cannot stall travel. */
    private static final long HEAVY_WAIT_NANOS = 5_000_000_000L;
    private static final long DRIP_NANOS = 200_000_000L;
    /** How long the heap may stay {@link #tight()} with no collection before that itself is a reason to be careful. */
    static final long TIGHT_WITHOUT_GC_NANOS = 2_000_000_000L;

    private static volatile boolean high;
    /** When there was last a sign of too little memory, by {@link System#nanoTime}. */
    private static long lastSign;
    /** The smallest share in use since the last sign, garbage included: no more than that was really in use. */
    private static double lowest;
    /** When that was seen. */
    private static long lowestAt;
    private static final AtomicBoolean everShort = new AtomicBoolean();
    /** Set the first time memory runs short in this game, until {@link #firstShortage} takes it. */
    private static final AtomicBoolean untold = new AtomicBoolean();
    private static final AtomicBoolean started = new AtomicBoolean();
    private static volatile long usedMib, mostMib;
    /** Long-lived heap pools captured when {@link #watch} starts, so {@link #tight()} ignores routine Eden growth. */
    private static volatile List<MemoryPoolMXBean> longLivedPools;
    /** The most the long-lived heap may grow to, once {@link #watch} looks; until then 0. */
    private static volatile long longLivedLimit;
    /** Test stand-in for the live heap; negative means the real one. Cleared by {@link #reset}. */
    private static volatile long overrideUsed = -1, overrideMax = -1;
    private static volatile boolean testWatching;
    private static final AtomicInteger heavy = new AtomicInteger();
    private static final AtomicLong nextDrip = new AtomicLong();
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final List<WeakReference<Hook>> hooks = new ArrayList<>();
    static final String SHRINK_THREAD_NAME = "Earth memory shrink";
    private static final AtomicBoolean shrinkQueued = new AtomicBoolean();
    private static final ExecutorService SHRINKER = createShrinker();

    private static ExecutorService createShrinker() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                NamedThreads.daemon(SHRINK_THREAD_NAME, Thread.MIN_PRIORITY));
        // Pre-start the single daemon thread before memory is ever exhausted.
        executor.prestartCoreThread();
        return executor;
    }

    private MemoryPressure() {}

    /**
     * A cache's trim, kept alive by the cache (this is held weakly here). {@link #keep} returns it
     * so the cache can store it; once the cache is gone the hook is dropped.
     */
    public static final class Hook {
        private final Runnable action;
        private Hook(Runnable action) { this.action = action; }
        void run() { action.run(); }
    }

    /** Remembers {@code shed} until the returned hook is itself forgotten. */
    public static Hook keep(Runnable shed) {
        Hook hook = new Hook(shed);
        synchronized (hooks) { hooks.add(new WeakReference<>(hook)); }
        return hook;
    }

    /** Whether to be careful with memory now: caches keep a quarter and far terrain slows until it frees up. */
    public static boolean high() { return high; }

    /**
     * Whether the heap has less than {@link #reserve(long)} free, including garbage a collection has
     * not taken yet. False until {@link #watch} (or a test) is looking, so unit tests with a small
     * heap are left alone.
     */
    public static boolean tight() {
        if (!watching()) return false;
        long most = maxBytes();
        return reserveGone(usedBytes(), overrideMax < 0 && longLivedLimit > 0 ? longLivedLimit : most, most);
    }

    /** Bytes kept free for work already in flight. At least 512 MiB, and an eighth of the heap when that is more. */
    static long reserve(long max) { return Math.max(512L << 20, max / 8); }

    /**
     * Whether {@code used} bytes leave less than the reserve free of the {@code limit} the long-lived heap may grow to, in a
     * heap of {@code most}. Where the limit is part of the heap, so is the reserve.
     */
    static boolean reserveGone(long used, long limit, long most) {
        return limit > 0 && most > 0 && limit - used < (double) reserve(most) / most * limit;
    }

    /** How many entries a cache that usually keeps {@code most} keeps now: a quarter while memory is short, at least two. */
    public static int scaled(int most) {
        return high ? Math.max(2, (int) (most * SHORT_SHARE)) : most;
    }

    /** True once, the first time memory runs short in this game: for telling the player. */
    public static boolean firstShortage() { return untold.compareAndSet(true, false); }

    /** The long-lived heap in use at the last look, in MiB. */
    public static long usedMib() { return usedMib; }

    /** The most memory Java may use, in MiB. */
    public static long mostMib() { return mostMib; }

    /**
     * Runs {@code work} as one heavy piece: while the heap is {@link #tight()}, only
     * {@link #HEAVY_WHEN_TIGHT} such pieces run at once. Nested calls on the same thread count as the
     * outer one, so a column and the tile it decodes do not wait on each other.
     */
    public static void runHeavy(Runnable work) {
        enterHeavy();
        try { work.run(); }
        finally { exitHeavy(); }
    }

    /** See {@link #runHeavy}. */
    public static void enterHeavy() {
        int depth = DEPTH.get();
        DEPTH.set(depth + 1);
        if (depth > 0) return;
        try {
            long start = System.nanoTime();
            while (true) {
                if (!tight()) { heavy.incrementAndGet(); return; }
                int running = heavy.get();
                if (running < HEAVY_WHEN_TIGHT && heavy.compareAndSet(running, running + 1)) return;
                if (System.nanoTime() - start >= HEAVY_WAIT_NANOS && drip()) return;
                Thread.sleep(20L);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            heavy.incrementAndGet();
        }
    }

    /** See {@link #runHeavy}. */
    public static void exitHeavy() {
        int depth = DEPTH.get();
        if (depth > 1) { DEPTH.set(depth - 1); return; }
        if (depth == 1) {
            DEPTH.remove();
            heavy.decrementAndGet();
        }
    }

    /** Whether the current thread already holds (or inherited) a {@link #runHeavy} slot. */
    public static boolean inHeavy() { return DEPTH.get() > 0; }

    /**
     * Runs {@code work} on a child thread (such as a virtual thread spawned by a worker already
     * holding a heavy slot). When {@code inherited} is true, the child inherits heavy depth without
     * taking or releasing a global slot so nested {@link #enterHeavy()} calls never self-stall.
     */
    public static void runWithInheritedHeavy(boolean inherited, Runnable work) {
        if (!inherited) { work.run(); return; }
        int previous = DEPTH.get();
        DEPTH.set(previous + 1);
        try {
            work.run();
        } finally {
            if (previous == 0) DEPTH.remove();
            else DEPTH.set(previous);
        }
    }

    /**
     * Wraps {@code task} for a child thread, inheriting the caller's heavy slot when one is held
     * so virtual threads spawned inside {@link #runHeavy} never deadlock waiting for a second slot.
     */
    public static Runnable wrapChild(Runnable task) {
        if (!inHeavy()) return task;
        return () -> runWithInheritedHeavy(true, task);
    }

    /** One extra heavy piece, no more than five a second, once {@link #enterHeavy} has waited out its pause. */
    private static boolean drip() {
        long now = System.nanoTime();
        long next = nextDrip.get();
        if (now < next || !nextDrip.compareAndSet(next, now + DRIP_NANOS)) return false;
        heavy.incrementAndGet();
        return true;
    }

    /** Starts watching, once per game; later calls do nothing. Never throws: without the means to look, memory never counts as short. */
    public static void watch(Consumer<String> log) {
        if (!started.compareAndSet(false, true)) return;
        try {
            Watcher.start(log);
        } catch (Throwable missing) {
            started.set(false);
            // A trimmed Java runtime without java.management: nothing to look at.
            log.accept("Earth Platform cannot watch memory here (" + missing + ")");
        }
    }

    /**
     * Whether G1 collected the whole heap because it could not make room for an allocation, by the collection's cause. One a
     * tool, a mod or a heap dump asked for has a cause of its own, as has one for class metadata, and neither says that memory
     * is short. The other collectors collect the whole heap as a matter of course, so for them only what is left counts.
     */
    static boolean allocationFailed(String collector, String cause) {
        return "G1 Old Generation".equals(collector) && cause != null && switch (cause) {
            case "G1 Compaction Pause", "G1 Evacuation Pause", "G1 Humongous Allocation", "Allocation Failure" -> true;
            default -> false;
        };
    }

    /** What one look or collection says: nothing, to be careful with memory, or that it is short. */
    enum Sign { NONE, CAREFUL, SHORT }

    /**
     * Takes in a {@code sign}, seen with {@code used} of {@code limit} bytes in use; {@code why} is for the log. Being careful
     * ends once a {@code reading} since was under {@link #LOW}, but not before {@link #HOLD_NANOS}.
     */
    private static void take(Sign sign, String why, long used, long limit, long most, boolean onlyLast, boolean reading, long now, Consumer<String> log) {
        boolean shed = false;
        String notice = null;
        synchronized (MemoryPressure.class) {
            usedMib = used >> 20;
            mostMib = most >> 20;
            double share = limit <= 0 ? 0 : (double) used / limit;
            if (sign != Sign.NONE) {
                // Two threads look, and the one that read the clock first may come second: what it saw undoes nothing newer.
                if (!high || now - lastSign > 0) lastSign = now;
                if (!high || now - lowestAt >= 0) {
                    lowest = share;
                    lowestAt = now;
                }
                shed = !high;
                high = true;
                if (sign == Sign.SHORT) {
                    if (everShort.compareAndSet(false, true)) {
                        untold.set(true);
                        notice = String.format(Locale.ROOT, "Memory is short (%d of %d MB in long-lived use%s): Earth keeps less in memory and makes far terrain more slowly until it frees up", usedMib, mostMib, why);
                    }
                }
            } else if (high) {
                if (reading && now - lastSign >= 0 && now - lowestAt >= 0 && (onlyLast || share < lowest)) {
                    lowest = share;
                    lowestAt = now;
                }
                if (lowest < LOW && now - lastSign >= HOLD_NANOS) high = false;
            }
        }
        if (notice != null) log.accept(notice);
        if (shed) scheduleShrink();
    }

    /**
     * Tells from the looks at the heap and from its collections whether to be careful with memory, and whether it is short.
     * How much is in use at some moment says little: that includes garbage, up to two thirds of it. What it takes to know
     * better depends on the collector.
     */
    static final class Judge {
        enum Kind {
            /** Looks for garbage beside the game and takes it away over several collections ({@link HighSpan}). */
            G1,
            /** Lets the long-lived heap fill and then collects it whole, or in one cycle: only what that left counts. */
            WHOLE,
            /** One whose collections nobody tells of. */
            UNTOLD
        }

        private final long limit, most;
        private final Consumer<String> log;
        private final HighSpan span = new HighSpan();
        private final TightSpan tight = new TightSpan();
        private final LiveClimb climb = new LiveClimb();
        private Kind kind;
        private int looksAbove;
        private long collections;
        /** The collections there had been at the last sign, or -1. */
        private long collectionsAtSign = -1;
        /** When less than {@link #LOW} was last seen in use, or else the first look, and the collections there had been. */
        private long lowAt, collectionsAtLow;
        private boolean looked;

        /** For a long-lived heap that may grow to {@code limit}, in a heap of {@code most}. */
        Judge(Kind kind, long limit, long most, Consumer<String> log) {
            this.kind = kind;
            this.limit = limit;
            this.most = most;
            this.log = log;
        }

        synchronized Kind kind() { return kind; }

        synchronized void untold() { kind = Kind.UNTOLD; }

        private boolean above(long used) { return (double) used / limit > HIGH; }

        /** Whether for a while nothing has shown that much of what fills the heap is garbage. */
        private boolean staysFull(long used, long now) {
            if (!looked || (double) used / limit < LOW && now - lowAt > 0) {
                looked = true;
                lowAt = now;
                collectionsAtLow = collections;
            }
            return now - lowAt >= FULL_NANOS && (kind == Kind.UNTOLD || collections - collectionsAtLow >= FULL_COLLECTIONS);
        }

        /**
         * After a collection that left {@code used} bytes in the long-lived heap. {@code pauses}: those of G1's searches so far,
         * or a negative number where nobody tells. {@code freed}: the bytes it took away in the whole heap, likewise.
         */
        synchronized void collected(String collector, String cause, long used, long freed, long pauses, long now) {
            boolean whole = collectsWholeHeap(collector);
            if (kind == Kind.WHOLE && !whole) return;
            collections++;
            Sign found = kind == Kind.G1 ? span.update((double) used / limit, pauses, collections, now) : Sign.NONE;
            boolean full = staysFull(used, now), climbs = climb.update(whole, used, freed, most);
            Sign sign = Sign.SHORT;
            String why = "";
            if (whole && above(used)) why = ", after a whole-heap collection";
            else if (whole && reserveGone(used, limit, most)) why = ", with little heap free";
            // With the reserve gone too, evacuations may have failed and taken nothing away: the whole collection that brings tells.
            else if (found == Sign.SHORT && !reserveGone(used, limit, most)) why = ", after its garbage was taken away";
            // One that made much room shows that garbage had filled the heap, and nothing is short.
            else if (allocationFailed(collector, cause)) sign = (double) used / limit < LOW ? Sign.NONE : Sign.CAREFUL;
            // What a young collection left is mostly garbage where the game lets go of much, unless one after another finds hardly any.
            else sign = found != Sign.NONE || (full || climbs) && reserveGone(used, limit, most) ? Sign.CAREFUL : Sign.NONE;
            if (sign != Sign.NONE) collectionsAtSign = collections;
            take(sign, why, used, limit, most, kind == Kind.WHOLE, true, now, log);
        }

        /** Between collections, twice a second: {@code nearlyFull} is {@link #tight()}, {@code ran} the collections so far. */
        synchronized void look(long used, boolean nearlyFull, long pauses, long ran, long now) {
            Sign sign = Sign.NONE;
            boolean sustained = tight.update(nearlyFull, ran, now), full = staysFull(used, now);
            if (kind == Kind.G1) {
                // Without a collection since, this can only be a reason to be careful: a collection tells what it left itself.
                boolean found = span.update((double) used / limit, pauses, collections, now) != Sign.NONE || sustained && full;
                // Once for each collection: with none since, nothing new is known, and saying it again would only put off the end.
                if (found && (!high || collections != collectionsAtSign)) {
                    sign = Sign.CAREFUL;
                    collectionsAtSign = collections;
                }
            } else if (kind == Kind.UNTOLD) {
                looksAbove = above(used) ? Math.min(LOOKS_HIGH, looksAbove + 1) : 0;
                if (sustained && tight.collected()) sign = Sign.SHORT;
                else if (full && (sustained || looksAbove == LOOKS_HIGH)) sign = Sign.CAREFUL;
            }
            take(sign, sign == Sign.SHORT ? ", with little heap free" : "", used, limit, most, false, kind != Kind.WHOLE, now, log);
        }
    }

    /**
     * Whether this collector's collections go through all of the long-lived heap: the full collections of G1, Parallel and
     * Serial, and the cycles of ZGC and Shenandoah.
     */
    static boolean collectsWholeHeap(String collector) {
        return collector != null && switch (collector) {
            case "G1 Old Generation", "PS MarkSweep", "MarkSweepCompact", "ZGC Cycles", "ZGC Major Cycles", "Shenandoah Cycles" -> true;
            default -> false;
        };
    }

    /**
     * Dispatches {@link #shrinkNow} onto a dedicated daemon thread, coalescing concurrent triggers
     * so cache locks are never acquired synchronously on the JVM GC Notification thread.
     */
    static void scheduleShrink() {
        if (!shrinkQueued.compareAndSet(false, true)) return;
        try {
            SHRINKER.execute(() -> {
                shrinkQueued.set(false);
                shrinkNow();
            });
        } catch (Throwable failure) {
            shrinkQueued.set(false);
            throw failure;
        }
    }

    /** For tests: waits until all currently scheduled async shrinks have finished. */
    static void awaitShrink() {
        try {
            SHRINKER.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for async memory shrink", interrupted);
        } catch (TimeoutException timedOut) {
            throw new IllegalStateException("Timed out waiting for async memory shrink", timedOut);
        } catch (ExecutionException failed) {
            throw new IllegalStateException("Async memory shrink barrier failed", failed.getCause());
        }
    }

    /** Trims every cache that {@link #keep}s a hook. Safe from any thread; each cache takes its own lock. */
    static void shrinkNow() {
        List<Hook> live = new ArrayList<>();
        synchronized (hooks) {
            for (Iterator<WeakReference<Hook>> iterator = hooks.iterator(); iterator.hasNext(); ) {
                Hook hook = iterator.next().get();
                if (hook == null) iterator.remove();
                else live.add(hook);
            }
        }
        for (Hook hook : live) {
            try { hook.run(); }
            catch (RuntimeException ignored) { /* a cache mid-close; the next look tries again */ }
        }
    }

    /** For tests: back to a fresh game's state. Does not stop a watcher {@link #watch} already started. */
    static synchronized void reset() {
        high = false;
        lastSign = 0;
        lowest = 0;
        lowestAt = 0;
        everShort.set(false);
        untold.set(false);
        overrideUsed = -1;
        overrideMax = -1;
        testWatching = false;
        heavy.set(0);
        nextDrip.set(0);
        synchronized (hooks) { hooks.clear(); }
        awaitShrink();
    }

    /** For tests: pretend the heap has {@code used} of {@code max} bytes live, and that watching is on. */
    static void simulate(long used, long max) {
        overrideUsed = used;
        overrideMax = max;
        testWatching = true;
    }

    private static boolean watching() { return started.get() || testWatching; }

    private static long maxBytes() { return overrideMax >= 0 ? overrideMax : Runtime.getRuntime().maxMemory(); }

    private static long usedBytes() {
        if (overrideUsed >= 0) return overrideUsed;
        List<MemoryPoolMXBean> pools = longLivedPools;
        if (pools != null && !pools.isEmpty()) {
            long used = 0;
            for (MemoryPoolMXBean pool : pools) {
                try {
                    MemoryUsage usage = pool.getUsage();
                    if (usage != null) used += usage.getUsed();
                } catch (RuntimeException ignored) { /* a pool gone mid-look */ }
            }
            return Math.max(0, used);
        }
        Runtime runtime = Runtime.getRuntime();
        return Math.max(0, runtime.totalMemory() - runtime.freeMemory());
    }

    /**
     * Whether a GC bean or event name represents an evacuating/reclaiming collection rather than a
     * concurrent marking cycle (such as Java 21's {@code G1 Concurrent GC}), whose completion does
     * not evacuate Eden and would otherwise report pre-GC young garbage as a live-set shortage.
     */
    static boolean isEvacuatingCollector(String name) {
        if (name == null || name.isEmpty()) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("zgc")) return lower.contains("cycles");
        return !lower.contains("concurrent") && !lower.contains("pauses")
                && !lower.contains("remark") && !lower.contains("marking");
    }

    /** Whether a GC notification action represents an actual memory-reclaiming collection. */
    static boolean isEvacuatingAction(String action) {
        if (action == null || action.isEmpty()) return true;
        String lower = action.toLowerCase(Locale.ROOT);
        return !lower.contains("no gc") && !lower.contains("concurrent")
                && !lower.contains("pause") && !lower.contains("remark") && !lower.contains("marking");
    }

    /**
     * Whether {@code tight} has lasted through a collection, or for {@link #TIGHT_WITHOUT_GC_NANOS}
     * with none. The first look only remembers; a young collection's pause is not yet a short heap.
     */
    static final class TightSpan {
        private long collectionsAtStart = -1;
        private long since;
        private boolean collected;

        boolean update(boolean tight, long collections, long now) {
            if (!tight) { collectionsAtStart = -1; return false; }
            if (collectionsAtStart < 0) { collectionsAtStart = collections; since = now; return false; }
            collected = collections > collectionsAtStart;
            return collected || now - since >= TIGHT_WITHOUT_GC_NANOS;
        }

        /** Whether it lasted through a collection, rather than only for a while. */
        boolean collected() { return collected; }
    }

    /**
     * Whether the heap fills with things in use: {@link #CLIMBS} young collections in a row each left at least
     * {@link #CLIMB_SHARE} of the heap more than the one before, and kept {@link #CLIMB_KEPT} or more of what was new. What a
     * wave of garbage adds is taken away again in large part, or comes with one collection and not with several in a row.
     */
    static final class LiveClimb {
        private long left = -1;
        private int climbs;

        /** One collection: of the {@code whole} heap or not, the bytes it left, and those it {@code freed} or a negative number. */
        boolean update(boolean whole, long used, long freed, long most) {
            long more = used - left;
            boolean climbed = !whole && left >= 0 && freed >= 0 && more >= CLIMB_SHARE * most && more >= CLIMB_KEPT * (more + freed);
            climbs = climbed ? climbs + 1 : 0;
            left = used;
            return climbs >= CLIMBS;
        }
    }

    /**
     * Whether the long-lived heap stays above {@link #HIGH} though its garbage was taken away. G1 looks for that garbage
     * beside the game and then takes it away over several collections; until then what the game let go counts as in use, up
     * to two thirds of it in a session of travel. So the mark alone says nothing: only being above it through one whole
     * search and the {@link #COLLECTIONS_TO_CLEAR} after it means that memory is short. While these still take garbage away,
     * a {@link #STILL_CLEARING} of the heap or more, they are counted anew.
     *
     * <p>That can take minutes, as G1 begins a search and clears what it found only at young collections. Time is therefore a
     * reason to be careful, but only together with some collections: in a game that stands still there are none, and the heap
     * stays as full of garbage as the travel before left it.
     */
    static final class HighSpan {
        private boolean above, found;
        private long since, pausesAtStart, collectionsAtStart, foundAt, collectionsAtFound, collectionsAtFall;
        /** The share in use when those collections were last counted anew. */
        private double left;

        /**
         * One look or collection: the {@code share} of the long-lived heap in use, the {@code pauses} of the concurrent collector so
         * far, or a negative number where nobody tells, and the {@code collections} so far.
         */
        Sign update(double share, long pauses, long collections, long now) {
            boolean before = above;
            above = share > HIGH;
            if (!above) return Sign.NONE;
            if (!before) {
                found = false;
                since = now;
                pausesAtStart = pauses;
                collectionsAtStart = collections;
                return Sign.NONE;
            }
            if (!found) {
                if (pauses < 0 || pauses - pausesAtStart < PAUSES_A_SEARCH)
                    return now - since >= SEARCH_NANOS && collections - collectionsAtStart >= COLLECTIONS_TO_SEARCH ? Sign.CAREFUL : Sign.NONE;
                found = true;
                foundAt = now;
                collectionsAtFound = collectionsAtFall = collections;
                left = share;
            } else if (share <= left - STILL_CLEARING) {
                collectionsAtFall = collections;
                left = share;
            }
            if (collections - collectionsAtFall >= COLLECTIONS_TO_CLEAR) return Sign.SHORT;
            return now - foundAt >= CLEAR_NANOS && collections - collectionsAtFound >= COLLECTIONS_CLEARING ? Sign.CAREFUL : Sign.NONE;
        }
    }

    /** The part that needs java.management, kept apart so a runtime without it only goes unwatched. */
    static final class Watcher {
        private Watcher() {}

        static void start(Consumer<String> log) {
            List<MemoryPoolMXBean> pools = longLived(ManagementFactory.getMemoryPoolMXBeans());
            if (pools.isEmpty()) return;
            longLivedPools = List.copyOf(pools);
            List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
            List<GarbageCollectorMXBean> evacuating = evacuating(collectors);
            List<GarbageCollectorMXBean> whole = wholeHeap(collectors), searching = searching(collectors);
            long most = Runtime.getRuntime().maxMemory();
            long limit = limit(pools, most);
            longLivedLimit = limit;
            Judge judge = new Judge(kind(collectors), limit, most, log);
            if (!listen(evacuating, pools, searching, judge)) judge.untold();
            Thread watcher = new Thread(() -> {
                long wholeBefore = collections(whole);
                while (!Thread.currentThread().isInterrupted()) {
                    long used = 0;
                    for (MemoryPoolMXBean pool : pools) {
                        try { used += pool.getUsage().getUsed(); } catch (RuntimeException ignored) { /* a pool gone mid-look */ }
                    }
                    long wholeNow = collections(whole), now = System.nanoTime();
                    if (wholeNow > wholeBefore && judge.kind() == Judge.Kind.UNTOLD) judge.collected(whole.get(0).getName(), null, used, -1, -1, now);
                    judge.look(used, tight(), pauses(searching), collections(evacuating), now);
                    wholeBefore = wholeNow;
                    try { Thread.sleep(LOOK_MS); } catch (InterruptedException stop) { return; }
                }
            }, "Earth memory watch");
            watcher.setDaemon(true);
            watcher.setPriority(Thread.MIN_PRIORITY);
            watcher.start();
        }

        /**
         * After each evacuating collection, on a HotSpot JVM, has the {@link Judge} look at the heap it left. A poll
         * every half second can miss that by landing in the next peak.
         * Concurrent marking cycles (e.g. {@code G1 Concurrent GC}) do not evacuate Eden and are skipped.
         * The com.sun class is loaded by name so a Java release compile, which cannot see it, still builds.
         */
        @SuppressWarnings("unchecked")
        private static boolean listen(List<GarbageCollectorMXBean> collectors, List<MemoryPoolMXBean> longLived, List<GarbageCollectorMXBean> searching, Judge judge) {
            boolean told = false;
            try {
                Class<?> type = Class.forName("com.sun.management.GarbageCollectionNotificationInfo");
                var from = type.getMethod("from", CompositeData.class);
                var getGcName = type.getMethod("getGcName");
                var getGcAction = type.getMethod("getGcAction");
                var getGcCause = type.getMethod("getGcCause");
                var getGcInfo = type.getMethod("getGcInfo");
                Class<?> infoType = Class.forName("com.sun.management.GcInfo");
                var getBefore = infoType.getMethod("getMemoryUsageBeforeGc");
                var getAfter = infoType.getMethod("getMemoryUsageAfterGc");
                List<MemoryPoolMXBean> heap = heap(ManagementFactory.getMemoryPoolMXBeans());
                String note = (String) type.getField("GARBAGE_COLLECTION_NOTIFICATION").get(null);
                for (GarbageCollectorMXBean collector : collectors) {
                    if (!(collector instanceof NotificationEmitter emitter)) continue;
                    emitter.addNotificationListener((notification, handback) -> {
                        if (!note.equals(notification.getType())) return;
                        try {
                            Object info = from.invoke(null, notification.getUserData());
                            String gcName = (String) getGcName.invoke(info);
                            String gcAction = (String) getGcAction.invoke(info);
                            if (!isEvacuatingCollector(gcName) || !isEvacuatingAction(gcAction)) return;
                            Object gcInfo = getGcInfo.invoke(info);
                            Map<String, MemoryUsage> before = (Map<String, MemoryUsage>) getBefore.invoke(gcInfo);
                            Map<String, MemoryUsage> after = (Map<String, MemoryUsage>) getAfter.invoke(gcInfo);
                            long used = used(after, longLived), freed = Math.max(0, used(before, heap) - used(after, heap));
                            judge.collected(gcName, (String) getGcCause.invoke(info), used, freed, pauses(searching), System.nanoTime());
                        } catch (Throwable ignored) { /* one odd notification; the poll still looks */ }
                    }, null, null);
                    told = true;
                }
            } catch (Throwable missing) {
                // No HotSpot notification: the poll is all there is.
                told = false;
            }
            return told;
        }

        /** Collectors that evacuate/reclaim heap memory (excluding concurrent marking cycles like {@code G1 Concurrent GC}). */
        static List<GarbageCollectorMXBean> evacuating(List<GarbageCollectorMXBean> all) {
            List<GarbageCollectorMXBean> out = new ArrayList<>();
            for (GarbageCollectorMXBean collector : all) {
                if (isEvacuatingCollector(collector.getName())) out.add(collector);
            }
            return out.isEmpty() ? all : out;
        }

        private static long used(Map<String, MemoryUsage> usages, List<MemoryPoolMXBean> pools) {
            long used = 0;
            for (MemoryPoolMXBean pool : pools) {
                MemoryUsage usage = usages.get(pool.getName());
                if (usage != null) used += usage.getUsed();
            }
            return used;
        }

        private static List<MemoryPoolMXBean> heap(List<MemoryPoolMXBean> all) {
            List<MemoryPoolMXBean> heap = new ArrayList<>();
            for (MemoryPoolMXBean pool : all) if (pool.getType() == MemoryType.HEAP) heap.add(pool);
            return heap;
        }

        /**
         * The heap pools that hold what lives on: all heap pools but the young ones (eden and survivor),
         * which fill and empty many times a second. For a collector with one pool for everything, that one.
         */
        static List<MemoryPoolMXBean> longLived(List<MemoryPoolMXBean> all) {
            List<MemoryPoolMXBean> heap = new ArrayList<>(), old = new ArrayList<>();
            for (MemoryPoolMXBean pool : all) {
                if (pool.getType() != MemoryType.HEAP) continue;
                heap.add(pool);
                String name = pool.getName().toLowerCase(Locale.ROOT);
                if (!name.contains("eden") && !name.contains("survivor") && !name.contains("young") && !name.contains("nursery")) old.add(pool);
            }
            return old.isEmpty() ? heap : old;
        }

        /** The most the long-lived heap may grow to: with Parallel and Serial two thirds of the heap, so all of it is never reached. */
        static long limit(List<MemoryPoolMXBean> longLived, long most) {
            long limit = 0;
            for (MemoryPoolMXBean pool : longLived) {
                long max = pool.getUsage().getMax();
                if (max <= 0) return most;
                limit += max;
            }
            return Math.min(limit, most);
        }

        static Judge.Kind kind(List<GarbageCollectorMXBean> all) {
            for (GarbageCollectorMXBean collector : all) if (collector.getName().startsWith("G1")) return Judge.Kind.G1;
            return wholeHeap(all).isEmpty() ? Judge.Kind.UNTOLD : Judge.Kind.WHOLE;
        }

        static List<GarbageCollectorMXBean> wholeHeap(List<GarbageCollectorMXBean> all) {
            List<GarbageCollectorMXBean> whole = new ArrayList<>();
            for (GarbageCollectorMXBean collector : all) {
                if (collectsWholeHeap(collector.getName())) whole.add(collector);
            }
            return whole;
        }

        /** G1's collector that looks for garbage in the long-lived heap beside the game, where Java tells of it (from 20 on). */
        static List<GarbageCollectorMXBean> searching(List<GarbageCollectorMXBean> all) {
            List<GarbageCollectorMXBean> searching = new ArrayList<>();
            for (GarbageCollectorMXBean collector : all) if (collector.getName().equals("G1 Concurrent GC")) searching.add(collector);
            return searching;
        }

        /** Pauses of G1's searches so far, or -1 where Java does not tell of them. */
        private static long pauses(List<GarbageCollectorMXBean> searching) { return searching.isEmpty() ? -1 : collections(searching); }

        private static long collections(List<GarbageCollectorMXBean> collectors) {
            long count = 0;
            for (GarbageCollectorMXBean collector : collectors) count += Math.max(0, collector.getCollectionCount());
            return count;
        }
    }
}
