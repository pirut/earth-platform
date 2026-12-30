package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.function.LongPredicate;

/**
 * Keys asked for that brought nothing back (no answer in time, or refused). They are asked again those missed fewest
 * times first, and among those in the plan's order, in no more than a share of the request window: a server whose data
 * for them is down would otherwise have them fill the whole window at every plan, and the keys behind them, those that
 * would come among them, never be asked. A server only slow keeps the view's order: what it missed once all comes
 * before what it missed twice. Game thread.
 */
final class FarUnanswered {
    /** Most kept; past it those missed most are forgotten, and asked for like any other. */
    private static final int MOST = 1 << 17;
    /** How often each was missed, and by that the keys in the order to ask them again. */
    private final Long2IntOpenHashMap misses = new Long2IntOpenHashMap();
    private final Int2ObjectAVLTreeMap<LongLinkedOpenHashSet> turns = new Int2ObjectAVLTreeMap<>();
    /** Whose turn it is where the window has one place: an unanswered key's, or a fresh one's. */
    private boolean retry;

    /** A key asked for brought nothing. */
    void missed(long key) {
        int times = misses.get(key);
        if (times > 0) unplace(key, times);
        misses.put(key, times + 1);
        place(key, times + 1);
        if (misses.size() > MOST) answered(turns.get(turns.lastIntKey()).lastLong());
    }

    void answered(long key) {
        int times = misses.remove(key);
        if (times > 0) unplace(key, times);
    }

    boolean isEmpty() { return misses.isEmpty(); }
    int size() { return misses.size(); }

    private void place(long key, int times) {
        LongLinkedOpenHashSet keys = turns.get(times);
        if (keys == null) turns.put(times, keys = new LongLinkedOpenHashSet());
        keys.add(key);
    }

    private void unplace(long key, int times) {
        LongLinkedOpenHashSet keys = turns.get(times);
        keys.remove(key);
        if (keys.isEmpty()) turns.remove(times);
    }

    /** A new plan: what it no longer holds and is not {@code asked} for is forgotten, and the rest take its order. */
    void planned(LongList plan, LongSet asked) {
        if (misses.isEmpty()) return;
        var before = new Long2IntOpenHashMap(misses);
        misses.clear();
        turns.clear();
        for (int i = 0; i < plan.size(); i++) keep(plan.getLong(i), before);
        for (var it = asked.iterator(); it.hasNext(); ) keep(it.nextLong(), before);
    }

    private void keep(long key, Long2IntOpenHashMap before) {
        int times = before.remove(key);
        if (times == 0) return;
        misses.put(key, times);
        place(key, times);
    }

    /**
     * As {@link FarRequests#next}, the keys whose turn it is taken first: adds to {@code keys} up to {@code room} in all,
     * of the unanswered as many as leave no more than half the {@code window} of them among those {@code requested}, one
     * at least (a window of one is theirs every other time), and then from the plan from {@code planned} on, none of
     * them unanswered. Returns where in the plan it stopped.
     */
    int next(LongList plan, int planned, int room, int window, LongSet requested, LongPredicate onItsWay, LongArrayList keys) {
        if (misses.isEmpty()) return FarRequests.next(plan, planned, room, onItsWay, keys);
        again(room, window, requested, onItsWay, keys);
        return FarRequests.next(plan, planned, room, fresh(onItsWay), keys);
    }

    /** {@code onItsWay}, and the unanswered as well: what is left to ask for in the plan's order. */
    LongPredicate fresh(LongPredicate onItsWay) {
        return misses.isEmpty() ? onItsWay : key -> misses.containsKey(key) || onItsWay.test(key);
    }

    private void again(int room, int window, LongSet requested, LongPredicate onItsWay, LongArrayList keys) {
        int most = window / 2;
        if (most == 0) {
            if (requested.isEmpty()) retry = !retry;
            if (!retry) return;
            most = 1;
        }
        for (var it = requested.iterator(); it.hasNext(); ) if (misses.containsKey(it.nextLong())) most--;
        for (LongLinkedOpenHashSet turn : turns.values()) {
            for (var it = turn.iterator(); it.hasNext(); ) {
                if (most <= 0 || keys.size() >= room) return;
                long key = it.nextLong();
                if (requested.contains(key) || onItsWay.test(key)) continue;
                keys.add(key);
                most--;
            }
        }
    }
}
