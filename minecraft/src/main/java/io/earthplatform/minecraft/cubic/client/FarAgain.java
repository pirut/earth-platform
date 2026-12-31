package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.function.LongPredicate;

/**
 * Asks again for held columns that may have been built on since (see {@link FarUnsure}), behind all land still missing:
 * these are drawn already. They take a quarter of the request window at most, so that new land never waits for them; and
 * one that was asked for and never came goes behind all the others, or a few hundred the server cannot make now would
 * be asked for at every plan and no other ever. Render thread only.
 */
final class FarAgain {
    /** The share of the request window these may take. */
    private static final int SHARE = 4;
    private LongArrayList plan = new LongArrayList();
    private int at;
    /** Those asked for and not answered yet, and when those were let go of that never were. */
    private final LongOpenHashSet open = new LongOpenHashSet();
    private Long2IntOpenHashMap unanswered = new Long2IntOpenHashMap();

    /**
     * Takes a new plan's keys, after {@link #letGo} has told of those that never came: in its order those never tried,
     * then the others, the longest ago first. Those that may not be asked for {@code yet} are left out until a later
     * plan, or they would use up the looks of {@link #next}, which every plan begins again.
     */
    void plan(LongArrayList keys, LongPredicate yet) {
        at = 0;
        LongArrayList untried = new LongArrayList(keys.size()), tried = new LongArrayList();
        var still = new Long2IntOpenHashMap();
        for (int i = 0; i < keys.size(); i++) {
            long key = keys.getLong(i);
            boolean before = unanswered.containsKey(key);
            if (before) still.put(key, unanswered.get(key));
            if (yet.test(key)) (before ? tried : untried).add(key);
        }
        FarRenderer.sortByRank(tried, still::get);
        untried.addAll(tried);
        plan = untried;
        unanswered = still;
    }

    private static int share(int window) { return Math.max(1, window / SHARE); }

    /** How many more may be asked for in a request window of {@code window}. */
    private int room(int window) { return share(window) - open.size(); }

    /** How many are open past their share of the window, which has got smaller since: those take no room from other land. */
    int beyond(int window) { return Math.max(0, open.size() - share(window)); }

    /** Whether there is one to ask for now. */
    boolean waiting(int window) { return at < plan.size() && room(window) > 0; }

    /** Keys looked at in one call: going over a whole view of them took 1 to 3 ms. */
    private static final int LOOKS = 2048;

    /** Adds to {@code keys}, which is empty, the next ones not {@code onItsWay}, {@code most} at the most; they count as asked for. */
    void next(int most, int window, LongPredicate onItsWay, LongArrayList keys) {
        at = FarRequests.next(plan.subList(0, Math.min(plan.size(), at + LOOKS)), at, Math.min(most, room(window)), onItsWay, keys);
        open.addAll(keys);
    }

    /** A request was let go of at tick {@code now}, {@code late} if it was not answered in time. Whether it was one of these. */
    boolean letGo(long key, boolean late, int now) {
        if (!open.remove(key)) return false;
        if (late) unanswered.put(key, now);
        return true;
    }

    void answered(long key) {
        open.remove(key);
        unanswered.remove(key);
    }
}
