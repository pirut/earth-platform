package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongList;

/**
 * When each column was asked for: the first and the last request of a row of them with no more than {@link #LONGEST}
 * between one and the next. Which request an answer is for cannot be told, nor whether it is for one at all, so answers
 * change nothing here: {@link FarUnsure} goes by the oldest the answer can be. Render thread only.
 */
final class FarAsks {
    /** No request: longer ago than any. */
    static final int NONE = Integer.MIN_VALUE / 2;
    /** No answer is on its way for a minute: a connection silent for half of it is closed. */
    static final int LONGEST = 1200;
    private static final int LEAST_PRUNED = 1 << 14;
    /** By key, the first tick in the upper half and the last in the lower. */
    private final Long2LongOpenHashMap asks = new Long2LongOpenHashMap();
    private int pruned = LEAST_PRUNED;

    FarAsks() { asks.defaultReturnValue(pack(NONE, NONE)); }

    private static long pack(int first, int last) { return (long) first << 32 | last & 0xFFFFFFFFL; }

    void asked(LongList keys, int now) {
        for (int i = 0; i < keys.size(); i++) {
            long key = keys.getLong(i);
            int first = first(key, now);
            asks.put(key, pack(first == NONE ? now : first, now));
        }
        if (asks.size() < pruned) return;
        for (var it = asks.long2LongEntrySet().fastIterator(); it.hasNext(); ) if (now - (int) it.next().getLongValue() > LONGEST) it.remove();
        pruned = Math.max(LEAST_PRUNED, 2 * asks.size());
    }

    /** The first of the requests that end with the last one, or {@link #NONE} if that is over {@link #LONGEST} old. */
    int first(long key, int now) {
        long ticks = asks.get(key);
        return now - (int) ticks > LONGEST ? NONE : (int) (ticks >> 32);
    }

    /** The earlier {@link #first} of these requests and those {@code others}, or {@link #NONE} if neither has one. */
    int firstOf(FarAsks others, long key, int now) {
        int first = first(key, now), other = others.first(key, now);
        return first == NONE ? other : other == NONE ? first : Math.min(first, other);
    }

    /** The last request, or {@link #NONE} as for {@link #first}. */
    int last(long key, int now) {
        int last = (int) asks.get(key);
        return now - last > LONGEST ? NONE : last;
    }

    /** Whether it was asked for less than {@code within} ticks ago, answered or not. */
    boolean recent(long key, int within, int now) { return now - (int) asks.get(key) < within; }

    int size() { return asks.size(); }
}
