package io.earthplatform.geography.globe;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The few decoded blocks of one source that each thread read last, so that most reads skip the lock of the source's shared
 * memory. A thread that goes idle would keep its blocks for as long as it lives, and there are some sixty far terrain
 * threads: after ten places they held 1.5 GB, most of it places the player had left, beside shared memories that were well
 * within their limits. So a block no read has used for {@link #KEEP_TICKS} ticks is let go, and all threads' blocks together
 * stay within {@link #most} bytes, the ones used longest ago going first. Letting go costs no more than one look in the
 * shared memory, and never changes what is read.
 *
 * @param <T> a decoded block: an array, or something {@link Sized}
 */
final class ThreadTiles<T> {
    /** A block that is not simply an array. */
    interface Sized { long bytes(); }

    private static final long TICK_MS = 5000;
    /** Ticks a block is kept after its last use: ten to fifteen seconds. */
    static final int KEEP_TICKS = 2;
    /** Every source's, held weakly: a source that is gone takes its blocks with it. */
    private static final Queue<WeakReference<ThreadTiles<?>>> ALL = new ConcurrentLinkedQueue<>();
    /** The time in ticks. Read at every use of a block, written once a tick. */
    private static volatile int tick;

    private final int size;
    private final Queue<WeakReference<Slots<T>>> threads = new ConcurrentLinkedQueue<>();
    private final ThreadLocal<Slots<T>> mine = ThreadLocal.withInitial(this::slots);

    ThreadTiles(int size) {
        this.size = size;
        ALL.add(new WeakReference<>(this));
        Sweeper.start();
    }

    private static final class Entry<T> {
        final long key;
        final T tile;
        int used;
        Entry(long key, T tile) { this.key = key; this.tile = tile; used = tick; }
    }

    /** One thread's blocks. Only that thread puts them in; the sweeper takes them out, so each is read once into a local. */
    static final class Slots<T> {
        private final Entry<T>[] entries;
        private int cursor;

        @SuppressWarnings("unchecked")
        private Slots(int size) { entries = new Entry[size]; }

        /** The block, or null where this thread does not have it. */
        T get(long key) {
            Entry<T> last = entries[cursor];
            if (last != null && last.key == key) return used(last);
            for (int i = 0; i < entries.length; i++) {
                Entry<T> entry = entries[i];
                if (entry != null && entry.key == key) {
                    cursor = i;
                    return used(entry);
                }
            }
            return null;
        }

        /** Keeps a block in place of the one put in longest ago. */
        void put(long key, T tile) {
            int next = cursor + 1 == entries.length ? 0 : cursor + 1;
            entries[next] = new Entry<>(key, tile);
            cursor = next;
        }

        /** As {@link #get(long)} for a reader that gives each key a slot of its own, with {@link #put(int, long, Object)}. */
        T get(int slot, long key) {
            Entry<T> entry = entries[slot];
            return entry != null && entry.key == key ? used(entry) : null;
        }

        void put(int slot, long key, T tile) { entries[slot] = new Entry<>(key, tile); }

        private static <T> T used(Entry<T> entry) {
            int now = tick;
            if (entry.used != now) entry.used = now;
            return entry.tile;
        }
    }

    /** This thread's blocks. */
    Slots<T> mine() { return mine.get(); }

    /** New slots for a thread that keeps them itself. */
    Slots<T> slots() {
        Slots<T> slots = new Slots<>(size);
        threads.add(new WeakReference<>(slots));
        return slots;
    }

    /**
     * A block some thread still has, or null. For a source whose shared memory has let it go: decoding it again would cost
     * the time and hold it twice.
     */
    T held(long key) {
        for (WeakReference<Slots<T>> thread : threads) {
            Slots<T> slots = thread.get();
            if (slots == null) continue;
            for (Entry<T> entry : slots.entries) if (entry != null && entry.key == key) return entry.tile;
        }
        return null;
    }

    /** The most all threads' blocks may take: a sixteenth of the memory Java may use, a quarter of that while it is short. */
    static long most() {
        long usual = Math.clamp(Runtime.getRuntime().maxMemory() / 16, 64L << 20, 512L << 20);
        return MemoryPressure.high() ? usual / 4 : usual;
    }

    /** A block in some slot of some thread, for the sweep. */
    private record Kept(Entry<?>[] entries, int slot, Entry<?> entry) {
        void drop() { if (entries[slot] == entry) entries[slot] = null; }
    }

    /**
     * Lets go of blocks not used for {@code keep} ticks, then of those used longest ago until no more than {@code most} bytes
     * remain, a block several threads have counted once. Returns the bytes that remain. A thread may put a block in a slot
     * just as it is emptied: it then reads that block from the shared memory again, no more.
     */
    static synchronized long sweep(int keep, long most) {
        int now = tick;
        List<Kept> kept = new ArrayList<>();
        for (Iterator<WeakReference<ThreadTiles<?>>> all = ALL.iterator(); all.hasNext(); ) {
            ThreadTiles<?> tiles = all.next().get();
            if (tiles == null) all.remove();
            else tiles.collect(now, keep, kept);
        }
        // Newest first, so that a block is counted at its latest use.
        kept.sort((a, b) -> Integer.compare(now - a.entry.used, now - b.entry.used));
        Map<Object, Boolean> counted = new IdentityHashMap<>();
        long bytes = 0;
        for (Kept one : kept) {
            Boolean stays = counted.get(one.entry.tile);
            if (stays == null) {
                long size = bytes(one.entry.tile);
                stays = bytes + size <= most;
                if (stays) bytes += size;
                counted.put(one.entry.tile, stays);
            }
            if (!stays) one.drop();
        }
        return bytes;
    }

    private void collect(int now, int keep, List<Kept> kept) {
        for (Iterator<WeakReference<Slots<T>>> each = threads.iterator(); each.hasNext(); ) {
            Slots<T> slots = each.next().get();
            if (slots == null) { each.remove(); continue; }
            Entry<T>[] entries = slots.entries;
            for (int i = 0; i < entries.length; i++) {
                Entry<T> entry = entries[i];
                if (entry == null) continue;
                Kept one = new Kept(entries, i, entry);
                if (now - entry.used > keep) one.drop();
                else kept.add(one);
            }
        }
    }

    static long bytes(Object tile) {
        return switch (tile) {
            case float[] floats -> 16 + 4L * floats.length;
            case int[] ints -> 16 + 4L * ints.length;
            case byte[] bytes -> 16 + (long) bytes.length;
            case Sized sized -> sized.bytes();
            default -> throw new IllegalArgumentException("A block of unknown size: " + tile.getClass());
        };
    }

    /** One tick later: what the sweeper does, and tests in its place. */
    static long tick() {
        tick++;
        return sweep(MemoryPressure.high() ? 0 : KEEP_TICKS, most());
    }

    /** Started with the first source, for the life of the game. */
    private static final class Sweeper {
        /** Held here, or it would be forgotten. */
        @SuppressWarnings("unused")
        private static final MemoryPressure.Hook PRESSURE = MemoryPressure.keep(() -> sweep(0, most()));

        static {
            ScheduledThreadPoolExecutor sweeper = new ScheduledThreadPoolExecutor(1, NamedThreads.daemon("earth-tile-sweep", Thread.MIN_PRIORITY));
            sweeper.scheduleWithFixedDelay(() -> {
                try { tick(); }
                catch (RuntimeException failure) { /* the next tick tries again */ }
            }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
        }

        static void start() {}
    }
}
