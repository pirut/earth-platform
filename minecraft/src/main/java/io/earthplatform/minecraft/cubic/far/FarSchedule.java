package io.earthplatform.minecraft.cubic.far;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.util.PriorityQueue;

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
    /** Returned by {@link #take} when nothing waits. */
    static final long NONE = Long.MIN_VALUE;

    /** Each waiting column's place: its round (newer is lower) above its place in the round, and whether a zoomed view asked. */
    private final Long2LongOpenHashMap places = new Long2LongOpenHashMap();
    /** {place, key} by place; an entry whose column has since moved or gone is skipped when it comes up. */
    private final PriorityQueue<long[]> order = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
    private long round = Integer.MAX_VALUE;
    private int next;
    private boolean zoomedTaken;

    FarSchedule() { places.defaultReturnValue(NONE); }

    /** Starts a new round: the columns put from here on come before all that wait now. */
    void again() {
        round--;
        next = 0;
    }

    /** Whether a column waits. */
    boolean waits(long key) { return places.containsKey(key); }

    /** Puts a column at the end of the newest round, moving it there if it waits already. */
    void put(long key, boolean zoomed) {
        long place = round << 32 | (long) next++ << 1 | (zoomed ? 1 : 0);
        places.put(key, place);
        order.add(new long[] {place, key});
        // Each time a column moves its old entry stays until it comes up, and those of old rounds never would.
        if (order.size() > 2 * places.size() + 1024) {
            order.clear();
            for (var entry : places.long2LongEntrySet()) order.add(new long[] {entry.getLongValue(), entry.getLongKey()});
        }
    }

    /** Takes the column to make next, or {@link #NONE}. */
    long take() {
        for (long[] entry; (entry = order.poll()) != null; ) {
            if (places.get(entry[1]) != entry[0]) continue;
            places.remove(entry[1]);
            zoomedTaken = (entry[0] & 1) != 0;
            return entry[1];
        }
        return NONE;
    }

    /** Whether the column last taken was asked for by a zoomed view. */
    boolean zoomedTaken() { return zoomedTaken; }

    int size() { return places.size(); }
}
