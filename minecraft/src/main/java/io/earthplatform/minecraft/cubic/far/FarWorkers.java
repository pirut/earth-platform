package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.geography.globe.DataWaits;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.NamedThreads;
import io.earthplatform.geography.globe.TickShare;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Low-priority threads that make far columns, as many at once as keep the processor busy. Columns
 * made from data already at hand use the processor all the time, and {@code busy} of them run at
 * once. Over a new place most of a column's time went on downloads one after another, while the
 * processor sat idle: each column waiting on map data (see {@link DataWaits}) lets another start
 * in its place, up to {@code most} at once, so {@code busy} stay at work while the others'
 * downloads overlap, and columns whose data came in take turns at the processor again. Over Mount
 * Shasta on four cores, a first visit's far terrain took 58 s instead of 292 s (with the far
 * levels' climate fetched at once by {@code EarthGenerator.prepareFar}), and 41 s with the data on disk.
 */
public final class FarWorkers {
    /** Longest a column back from a wait on data waits for its turn at the processor: it may hold what those at work need. */
    private static final long TURN_NANOS = 250_000_000L;
    private static final long MEMORY_POLL_NANOS = 250_000_000L;

    /** Client far-mesher threads currently compiling meshes in this JVM (0 on dedicated servers). */
    private static final AtomicInteger ACTIVE_MESHERS = new AtomicInteger();

    private final int busy, most;
    private final ExecutorService threads;
    private final ReentrantLock lock = new ReentrantLock();
    /** Returning I/O-wait workers awaiting a CPU turn; signaled one-for-one instead of waking every thread. */
    private final Condition turnReady = lock.newCondition();
    /** New jobs awaiting an open execution slot; signaled only for the exact number of newly free slots. */
    private final Condition startReady = lock.newCondition();
    /** Columns being made; how many of them wait on map data, or with it in for their turn at the processor again. */
    private int running, waiting, turns, startWaiting;
    /** Set while cubes near players are waiting to be made: they come first, so no more than {@code busy} run. */
    private volatile boolean held;
    /** Processors yielded to quick stand-ins and active client meshers, which come off {@code busy}. */
    private volatile int taken;

    /** Default CPU-active far workers for a machine with {@code cores} logical processors when not overridden. */
    public static int defaultBusy(int cores) { return cores <= 8 ? Math.max(2, cores - 2) : Math.min(20, cores - 4); }

    /** Notes a client far-mesher thread entering mesh compilation so server far workers yield cores in singleplayer. */
    public static void mesherEnter() { ACTIVE_MESHERS.incrementAndGet(); }

    /** Notes a client far-mesher thread finishing mesh compilation. */
    public static void mesherExit() { ACTIVE_MESHERS.decrementAndGet(); }

    /** Client far-mesher threads actively compiling right now (0 on dedicated servers). */
    public static int activeMeshers() { return Math.max(0, ACTIVE_MESHERS.get()); }

    public FarWorkers(String name, int busy, int most) {
        this.busy = busy;
        this.most = Math.max(busy, most);
        // NORM_PRIORITY - 1 stays strictly below render/server threads while avoiding macOS E-core background throttling.
        ThreadFactory named = NamedThreads.numbered(name, Thread.NORM_PRIORITY - 1);
        threads = Executors.newFixedThreadPool(this.most, job -> named.newThread(() -> {
            DataWaits.watch(this::waiting);
            job.run();
        }));
    }

    /**
     * How many columns may run at once now: {@code busy} at work and as many more as wait on data, up
     * to {@code most}. Columns whose data came in go back to work before any new one starts.
     */
    public int allowed() {
        lock.lock();
        try { return allowedLocked(); }
        finally { lock.unlock(); }
    }

    private int cpuLimitLocked() {
        return held ? Math.min(busy, Math.max(2, busy / 2)) : busy;
    }

    private int allowedLocked() {
        // Half stay at the real columns: the ground right round the player is theirs, and it came seconds later with none.
        int atWork = Math.max((busy + 1) / 2, busy - taken);
        // While memory is short, half the usual at work and none more for those waiting on data: each column under way holds
        // its data and voxels, and on many cores a new place's columns all at once filled a 4 GB game in a big mod pack.
        if (MemoryPressure.high() || MemoryPressure.tight()) return Math.max(1, atWork / 2);
        // While near cubes wait, halve CPU-active far workers while still allowing I/O-waiting fetches to overlap.
        int base = held ? Math.min(atWork, Math.max(2, atWork / 2)) : atWork;
        return Math.min(most, base + waiting - turns);
    }

    /** Lock held: wakes only as many returning I/O workers and waiting starters as there are open slots. */
    private void wakeLocked() {
        if (turns > 0) {
            int freeTurns = Math.min(turns, Math.max(0, cpuLimitLocked() - (running - waiting)));
            for (int i = 0; i < freeTurns; i++) turnReady.signal();
        }
        if (startWaiting > 0) {
            int freeStarts = Math.min(startWaiting, Math.max(0, allowedLocked() - running));
            for (int i = 0; i < freeStarts; i++) startReady.signal();
        }
    }

    /** Holds the workers to {@code busy} while near cubes wait, so far downloads and work never hold them up. */
    public void hold(boolean held) {
        if (this.held == held) return;
        this.held = held;
        if (!held) {
            lock.lock();
            try { wakeLocked(); }
            finally { lock.unlock(); }
        }
    }

    /**
     * Leaves {@code taken} processors to the quick stand-ins (and active client meshers) being made: that many
     * fewer columns are at work, down to half of them. Stand-ins waiting on data take none, and columns under way finish.
     */
    public void giveWay(int taken) {
        int clamped = Math.max(0, taken);
        int before = this.taken;
        if (clamped == before) return;
        this.taken = clamped;
        if (clamped < before) {
            lock.lock();
            try { wakeLocked(); }
            finally { lock.unlock(); }
        }
    }

    private void waiting(boolean now) {
        lock.lock();
        try {
            if (now) {
                waiting++;
                wakeLocked();
                return;
            }
            // Back to work only while fewer than busy are, as a new column would start: a burst of columns whose
            // data came in together, or the many waiting while near cubes are made first, never crowds the processor.
            turns++;
            try {
                long left = TURN_NANOS;
                while (running - waiting >= cpuLimitLocked() && left > 0L) {
                    left = turnReady.awaitNanos(left);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                turns--;
                waiting--;
            }
        } finally {
            lock.unlock();
        }
    }

    public void execute(Runnable job) { execute(job, () -> {}); }

    /**
     * As {@link #execute(Runnable)}, with {@code done} run after, whether or not the job got to run. Not after a job
     * {@code shutdownNow} takes off the queue: nothing is counted after close.
     */
    public void execute(Runnable job, Runnable done) {
        threads.execute(() -> {
            try { run(job); }
            finally { done.run(); }
        });
    }

    private void run(Runnable job) {
        // Before taking a place, so a late server tick is not kept waiting by far terrain.
        TickShare.giveWay();
        lock.lock();
        try {
            startWaiting++;
            try {
                // Timed while memory is short, so columns start again once it frees up.
                while (running >= allowedLocked()) {
                    if (MemoryPressure.high() || MemoryPressure.tight()) startReady.awaitNanos(MEMORY_POLL_NANOS);
                    else startReady.await();
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                wakeLocked();
                return;
            } finally {
                startWaiting--;
            }
            running++;
        } finally {
            lock.unlock();
        }
        try { MemoryPressure.runHeavy(job); }
        finally {
            lock.lock();
            try {
                running--;
                wakeLocked();
            } finally {
                lock.unlock();
            }
        }
    }

    public void shutdownNow() { threads.shutdownNow(); }
}
