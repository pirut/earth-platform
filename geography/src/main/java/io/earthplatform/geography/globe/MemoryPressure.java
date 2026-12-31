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
 * <p>The second is {@link #high()}: the long-lived heap staying above {@link #HIGH} after its garbage was
 * looked for ({@link HighSpan}), a collection of the whole heap that still left it above that, or
 * a collection that left less than the reserve free. Then the globe's caches keep
 * a quarter of their entries (see {@link #scaled}) and far terrain makes fewer columns at once, and
 * they are trimmed then rather than whenever they next gain an entry. Memory counts as plentiful
 * again only once the long-lived part is under {@link #LOW} and has not been short for
 * {@link #HOLD_NANOS}.
 */
public final class MemoryPressure {
    /** Share of the most memory, held in the long-lived heap, that counts as running short. */
    static final double HIGH = 0.80;
    /** Share under which memory may count as plentiful again. */
    static final double LOW = 0.65;
    /** Share of their usual entries the in-memory caches keep while memory is short. */
    static final double SHORT_SHARE = 0.25;
    /** How long memory stays short after the last sign of it. */
    static final long HOLD_NANOS = 30_000_000_000L;
    private static final long LOOK_MS = 500;
    /**
     * Looks in a row above {@link #HIGH} before memory counts as short, with a collector that does not say when it has
     * looked for garbage in the long-lived heap: a second, past one late collection.
     */
    static final int LOOKS_HIGH = 2;
    /** Pauses of G1's concurrent collector in one search for garbage in the long-lived heap: remark and cleanup. */
    static final int PAUSES_A_SEARCH = 2;
    /** How long after such a search G1 may take to clear what it found; with most of it in use it hardly collects any more. */
    static final long CLEAR_NANOS = 10_000_000_000L;
    /** How long the long-lived heap may stay above {@link #HIGH} without a whole search: G1 need not start one. */
    static final long SEARCH_NANOS = 30_000_000_000L;
    /** Collections G1 spreads the taking away of what it found over (its {@code G1MixedGCCountTarget}). */
    static final int COLLECTIONS_TO_CLEAR = 8;
    /**
     * Heavy pieces of work (a far column, a tile decode) that may run at once while {@link #tight()}.
     * Enough for a task and the child task it is waiting on, not for every core at once.
     */
    static final int HEAVY_WHEN_TIGHT = 4;
    /** After this, one more heavy piece starts every {@link #DRIP_NANOS} so a stuck reading cannot stall travel. */
    private static final long HEAVY_WAIT_NANOS = 5_000_000_000L;
    private static final long DRIP_NANOS = 200_000_000L;
    /** How long the heap may stay {@link #tight()} with no collection before that itself counts as short. */
    static final long TIGHT_WITHOUT_GC_NANOS = 2_000_000_000L;

    private static volatile boolean high;
    /** When memory last looked short, by {@link System#nanoTime}. */
    private static long lastShort;
    private static final AtomicBoolean everShort = new AtomicBoolean();
    /** Set the first time memory runs short in this game, until {@link #firstShortage} takes it. */
    private static final AtomicBoolean untold = new AtomicBoolean();
    private static final AtomicBoolean started = new AtomicBoolean();
    private static volatile long usedMib, mostMib;
    /** Long-lived heap pools captured when {@link #watch} starts, so {@link #tight()} ignores routine Eden growth. */
    private static volatile List<MemoryPoolMXBean> longLivedPools;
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

    /** Whether memory is short now: caches keep a quarter and far terrain slows until it frees up. */
    public static boolean high() { return high; }

    /**
     * Whether the heap has less than {@link #reserve(long)} free, including garbage a collection has
     * not taken yet. False until {@link #watch} (or a test) is looking, so unit tests with a small
     * heap are left alone.
     */
    public static boolean tight() {
        if (!watching()) return false;
        long max = maxBytes();
        return max - usedBytes() < reserve(max);
    }

    /** Bytes kept free for work already in flight. At least 512 MiB, and an eighth of the heap when that is more. */
    static long reserve(long max) { return Math.max(512L << 20, max / 8); }

    /** Whether a collection that left {@code used} of {@code max} bytes live counts as short. */
    static boolean liveSetShort(long used, long max) { return max > 0 && max - used < reserve(max); }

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
     * One look, by the watcher thread or after a collection: {@code used} of the {@code limit} bytes the long-lived heap may
     * grow to ({@link Watcher#limit}), in a heap of {@code most}. Whether it {@code stays} above {@link #HIGH} (see
     * {@link HighSpan}), whether this is what a collection of the {@code wholeHeap} left, and whether a collection left the
     * live set short (or the heap has been {@link #tight()} with no collection for a while). What a collection of the whole
     * heap left is all in use, so above {@link #HIGH} that is short; one a tool or a mod asked for may leave most of it free,
     * and for some collectors it is routine. Sets {@link #high} and trims caches when it becomes short. Says when it changes,
     * at most once a {@link #HOLD_NANOS}.
     */
    static void looked(long used, long limit, long most, boolean stays, boolean wholeHeap, boolean sustainedTight, long now, Consumer<String> log) {
        looked(used, limit, most, stays, wholeHeap, false, sustainedTight, now, log);
    }

    /**
     * The whole heap was collected because an allocation failed ({@link #allocationFailed}): short at once, however much that
     * freed, as the game stood still for it and would again.
     */
    static void ranOut(long used, long limit, long most, long now, Consumer<String> log) {
        looked(used, limit, most, false, true, true, false, now, log);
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

    private static void looked(long used, long limit, long most, boolean stays, boolean wholeHeap, boolean ranOut, boolean sustainedTight,
                               long now, Consumer<String> log) {
        boolean shed = false;
        String notice = null;
        synchronized (MemoryPressure.class) {
            usedMib = used >> 20;
            mostMib = most >> 20;
            double share = limit <= 0 ? 0 : (double) used / limit;
            boolean leftFull = ranOut || wholeHeap && share > HIGH;
            boolean shortNow = leftFull || stays || sustainedTight;
            if (shortNow || (high && share >= LOW)) lastShort = now;
            if (!high && shortNow) {
                high = true;
                shed = true;
                if (everShort.compareAndSet(false, true)) {
                    untold.set(true);
                    boolean liveSet = sustainedTight && !leftFull && !stays;
                    String why = leftFull ? ", after a whole-heap collection" : liveSet ? ", with little heap free" : "";
                    String kind = liveSet ? "in use" : "in long-lived use";
                    notice = String.format(Locale.ROOT, "Memory is short (%d of %d MB %s%s): Earth keeps less in memory and makes far terrain more slowly until it frees up",
                            usedMib, mostMib, kind, why);
                }
            } else if (high && !shortNow && share < LOW && now - lastShort >= HOLD_NANOS) {
                high = false;
            }
        }
        if (notice != null) log.accept(notice);
        if (shed) scheduleShrink();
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
        lastShort = 0;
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
                && !lower.contains("remark") && !lower.contains("marking")
                && !lower.contains("cycles");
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

        boolean update(boolean tight, long collections, long now) {
            if (!tight) { collectionsAtStart = -1; return false; }
            if (collectionsAtStart < 0) { collectionsAtStart = collections; since = now; return false; }
            return collections > collectionsAtStart || now - since >= TIGHT_WITHOUT_GC_NANOS;
        }
    }

    /**
     * Whether the long-lived heap stays above {@link #HIGH} though its garbage was taken away. G1 looks for that garbage
     * beside the game and then takes it away over several collections; until then what the game let go counts as in use, up
     * to half of it in a session of travel. So the mark alone says nothing: only being above it through one whole search
     * and the collections after it does. Where nearly all of it is in use G1 may do neither for minutes, so both have an end:
     * {@link #CLEAR_NANOS} and {@link #SEARCH_NANOS}. Should memory run out before that, {@link #reserve(long)} tells.
     */
    static final class HighSpan {
        private int looks;
        private long since, pausesAtStart, collectionsAtFound = -1, foundAt;

        /**
         * One look: whether the heap is {@code above} the mark, the {@code pauses} of the concurrent collector so far, or a
         * negative number for a collector without one, and the {@code collections} so far.
         */
        boolean update(boolean above, long pauses, long collections, long now) {
            if (!above) { looks = 0; collectionsAtFound = -1; return false; }
            if (looks < LOOKS_HIGH) looks++;
            if (pauses < 0) return looks >= LOOKS_HIGH;
            if (looks == 1) { pausesAtStart = pauses; since = now; return false; }
            if (collectionsAtFound < 0) {
                if (pauses - pausesAtStart < PAUSES_A_SEARCH) return now - since >= SEARCH_NANOS;
                collectionsAtFound = collections;
                foundAt = now;
                return false;
            }
            return collections - collectionsAtFound >= COLLECTIONS_TO_CLEAR || now - foundAt >= CLEAR_NANOS;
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
            boolean told = listen(evacuating, pools, limit, most, log);
            // Parallel and Serial let the long-lived heap fill with garbage and then collect it whole: only what is left then says anything.
            boolean onlyWhole = told && !whole.isEmpty() && whole.stream().noneMatch(collector -> collector.getName().startsWith("G1"));
            Thread watcher = new Thread(() -> {
                HighSpan high = new HighSpan();
                long wholeBefore = collections(whole);
                TightSpan span = new TightSpan();
                while (!Thread.currentThread().isInterrupted()) {
                    long used = 0;
                    for (MemoryPoolMXBean pool : pools) {
                        try { used += pool.getUsage().getUsed(); } catch (RuntimeException ignored) { /* a pool gone mid-look */ }
                    }
                    long wholeNow = collections(whole);
                    long now = System.nanoTime();
                    boolean stays = high.update(!onlyWhole && (double) used / limit > HIGH, searching.isEmpty() ? -1 : collections(searching), collections(evacuating), now);
                    boolean sustained = span.update(tight(), collections(evacuating), now);
                    // Old-gen occupancy for the 80% mark; long-lived/simulated heap once tight persists.
                    long reportedUsed = sustained ? usedBytes() : used;
                    long reportedMax = sustained ? maxBytes() : most;
                    // By now other long-lived data came in, or garbage: what a collection left is better read from its notification.
                    boolean wholeUntold = !told && wholeNow > wholeBefore;
                    looked(reportedUsed, sustained ? reportedMax : limit, reportedMax, stays, wholeUntold, sustained, now, log);
                    wholeBefore = wholeNow;
                    try { Thread.sleep(LOOK_MS); } catch (InterruptedException stop) { return; }
                }
            }, "Earth memory watch");
            watcher.setDaemon(true);
            watcher.setPriority(Thread.MIN_PRIORITY);
            watcher.start();
        }

        /**
         * After each evacuating collection, on a HotSpot JVM, looks at the heap it left. A young collection that
         * freed the reserve does nothing; one that left the live set inside the reserve counts as short
         * at once, which a poll every half second can miss by landing in the next eden peak.
         * Concurrent marking cycles (e.g. {@code G1 Concurrent GC}) do not evacuate Eden and are skipped.
         * The com.sun class is loaded by name so a Java release compile, which cannot see it, still builds.
         */
        @SuppressWarnings("unchecked")
        private static boolean listen(List<GarbageCollectorMXBean> collectors, List<MemoryPoolMXBean> longLived, long limit, long most, Consumer<String> log) {
            boolean told = false;
            try {
                Class<?> type = Class.forName("com.sun.management.GarbageCollectionNotificationInfo");
                var from = type.getMethod("from", CompositeData.class);
                var getGcName = type.getMethod("getGcName");
                var getGcAction = type.getMethod("getGcAction");
                var getGcCause = type.getMethod("getGcCause");
                var getGcInfo = type.getMethod("getGcInfo");
                var getAfter = Class.forName("com.sun.management.GcInfo").getMethod("getMemoryUsageAfterGc");
                String note = (String) type.getField("GARBAGE_COLLECTION_NOTIFICATION").get(null);
                for (GarbageCollectorMXBean collector : collectors) {
                    if (!isEvacuatingCollector(collector.getName())) continue;
                    if (!(collector instanceof NotificationEmitter emitter)) continue;
                    emitter.addNotificationListener((notification, handback) -> {
                        if (!note.equals(notification.getType())) return;
                        try {
                            Object info = from.invoke(null, notification.getUserData());
                            String gcName = (String) getGcName.invoke(info);
                            String gcAction = (String) getGcAction.invoke(info);
                            if (!isEvacuatingCollector(gcName) || !isEvacuatingAction(gcAction)) return;
                            Object gcInfo = getGcInfo.invoke(info);
                            @SuppressWarnings("unchecked")
                            Map<String, MemoryUsage> after = (Map<String, MemoryUsage>) getAfter.invoke(gcInfo);
                            long used = 0;
                            for (MemoryPoolMXBean pool : longLived) {
                                MemoryUsage usage = after.get(pool.getName());
                                if (usage != null) used += usage.getUsed();
                            }
                            long now = System.nanoTime();
                            if (allocationFailed(gcName, (String) getGcCause.invoke(info))) ranOut(used, limit, most, now, log);
                            else if (collectsWholeHeap(gcName) || liveSetShort(used, most))
                                looked(used, limit, most, false, collectsWholeHeap(gcName), liveSetShort(used, most), now, log);
                        } catch (Throwable ignored) { /* one odd notification; the poll still looks */ }
                    }, null, null);
                    told = true;
                }
            } catch (Throwable missing) {
                // No HotSpot notification: the poll's two-second backstop is the whole of this signal.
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

        static boolean collectsWholeHeap(String collector) {
            return "G1 Old Generation".equals(collector) || "PS MarkSweep".equals(collector) || "MarkSweepCompact".equals(collector);
        }

        /** The collectors that stop everything to collect the whole heap: G1's and Parallel's and Serial's full collections. */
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

        private static long collections(List<GarbageCollectorMXBean> collectors) {
            long count = 0;
            for (GarbageCollectorMXBean collector : collectors) count += Math.max(0, collector.getCollectionCount());
            return count;
        }
    }
}
