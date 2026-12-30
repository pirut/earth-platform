package io.earthplatform.minecraft.cubic.far;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Arrays;

/**
 * One player's far columns waiting to be made, taken best first. The far workers used to make columns in the order
 * they were asked for, so what a player asked for before turning or moving was made ahead of what that player
 * looks at now, and the client could only keep the wait short by asking for little at a time, which left a fast
 * server idle between requests. Here the order follows the client's latest plan instead:
 * a client that has planned again says so (a request of no columns) and then asks for the head of its plan once
 * more, columns already waiting included. Those start a new round, which comes before every older one, in the order
 * listed; a column asked for again moves to its new place. What the client asks for after that, topping up further
 * down the same plan, goes on the end of the newest round.
 * <p>
 * A client that never says so gets its columns in the order asked, as before. Not thread-safe: the far server
 * locks round it.
 */
final class FarSchedule {
    // Level 8 at (0,0) is Long.MIN_VALUE. Use an invalid level (15) for an empty queue.
    static final long NONE = -1L;

    // One slot per distinct key. The newest round is the prefix ending at tail.
    // A turn moves the insertion point to the front in constant time. Reordering a
    // waiting key just splices its slot after tail, leaving the old suffix intact.
    // Slot zero anchors the list. Removed slots form a free list through next.
    private final Long2IntOpenHashMap slots = new Long2IntOpenHashMap();
    private long[] keys = new long[64];
    private int[] next = new int[64], prev = new int[64];
    private boolean[] zoomed = new boolean[64];
    /** Which request each column waits for (see {@link FarOutbox#ask}). */
    private long[] requests = new long[64];
    private int tail, free, used;
    private boolean zoomedTaken;
    private long requestTaken;

    void again() { tail = 0; }
    boolean waits(long key) { return slots.containsKey(key); }

    private int allocate() {
        if (free != 0) {
            int slot = free;
            free = next[slot];
            return slot;
        }
        if (++used == keys.length) {
            int n = used * 2;
            keys = Arrays.copyOf(keys, n);
            next = Arrays.copyOf(next, n);
            prev = Arrays.copyOf(prev, n);
            zoomed = Arrays.copyOf(zoomed, n);
            requests = Arrays.copyOf(requests, n);
        }
        return used;
    }

    private void unlink(int slot) {
        next[prev[slot]] = next[slot];
        prev[next[slot]] = prev[slot];
        if (tail == slot) tail = prev[slot];
    }

    boolean put(long key, boolean zoom) { return put(key, zoom, 0); }

    /** Puts a column at the end of the newest round, from its older place if it has one; true if it did not wait before. */
    boolean put(long key, boolean zoom, long request) {
        int slot = slots.get(key);
        boolean fresh = slot == 0;
        if (fresh) {
            slot = allocate();
            slots.put(key, slot);
            keys[slot] = key;
        } else if (slot == tail) {
            zoomed[slot] = zoom;
            requests[slot] = request;
            return false;
        } else {
            unlink(slot);
        }
        zoomed[slot] = zoom;
        requests[slot] = request;
        prev[slot] = tail;
        next[slot] = next[tail];
        prev[next[slot]] = slot;
        next[tail] = slot;
        tail = slot;
        return fresh;
    }

    long take() {
        int slot = next[0];
        if (slot == 0) return NONE;
        long key = keys[slot];
        zoomedTaken = zoomed[slot];
        requestTaken = requests[slot];
        drop(key);
        return key;
    }

    /** Takes a column out wherever it stands; false if it does not wait here. */
    boolean drop(long key) {
        int slot = slots.remove(key);
        if (slot == 0) return false;
        unlink(slot);
        next[slot] = free;
        free = slot;
        return true;
    }

    /** Takes every column out; returns how many there were. */
    int clear() {
        int size = slots.size();
        slots.clear();
        tail = free = used = next[0] = prev[0] = 0;
        return size;
    }

    boolean zoomedTaken() { return zoomedTaken; }
    /** The request the column last taken waited for. */
    long requestTaken() { return requestTaken; }
    int size() { return slots.size(); }
}
