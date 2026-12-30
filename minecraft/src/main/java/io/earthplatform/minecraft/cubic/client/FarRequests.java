package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.function.LongPredicate;

/**
 * The pure parts of how the far renderer asks the server for columns (see {@code FarRenderer#plan} and
 * {@code FarRenderer#request}), kept apart so they can be tested without a game.
 */
final class FarRequests {
    private FarRequests() {}

    /**
     * Whether a key of the plan is on its way or here already, and not to be asked for: its real column is held, or
     * asked for, or received and waiting to be read (in the decode queue or local pipe). A stand-in held or waiting
     * does not count: its real column is still to come.
     */
    static LongPredicate onItsWay(LongPredicate heldReal, LongPredicate asked, LongPredicate waitingReal) {
        return key -> heldReal.test(key) || asked.test(key) || waitingReal.test(key);
    }

    static LongPredicate onItsWay(LongPredicate heldReal, LongPredicate asked, FarDecodeQueue<?> decodes) {
        return onItsWay(heldReal, asked, decodes::waitingReal);
    }

    /**
     * Adds to {@code keys}, in the plan's order from {@code planned}, up to {@code room} keys not {@code onItsWay},
     * each once: a key can be in the plan twice (flying fast while zoomed, both what the view looks at and what the
     * levels want ahead), and the batch is asked for before any of it counts as asked for. Returns where in the plan
     * it stopped.
     */
    static int next(LongList plan, int planned, int room, LongPredicate onItsWay, LongArrayList keys) {
        if (planned >= plan.size() || keys.size() >= room) return planned;
        LongOpenHashSet batch = new LongOpenHashSet(keys);
        while (planned < plan.size() && keys.size() < room) {
            long key = plan.getLong(planned++);
            if (!onItsWay.test(key) && batch.add(key)) keys.add(key);
        }
        return planned;
    }

    /**
     * What the server is told when the plan is new, so that it makes what waits in this order: adds to {@code keys},
     * in the plan's order, the keys {@code asked} for and not back, and between them up to {@code room} keys not
     * {@code onItsWay}, which are also added to {@code fresh}; each once, {@code most} in all. Returns where in the
     * plan the keys not on their way stopped being taken, for the usual topping up to go on from.
     */
    static int again(LongList plan, int most, int room, LongPredicate asked, LongPredicate onItsWay, LongArrayList keys, LongArrayList fresh) {
        LongOpenHashSet batch = new LongOpenHashSet();
        int planned = 0;
        boolean full = room <= 0;
        for (int i = 0; i < plan.size() && keys.size() < most; i++) {
            long key = plan.getLong(i);
            if (asked.test(key)) { if (batch.add(key)) keys.add(key); }
            else if (!full && !onItsWay.test(key) && batch.add(key)) {
                keys.add(key);
                fresh.add(key);
                full = fresh.size() >= room;
            }
            if (!full) planned = i + 1;
        }
        return planned;
    }

    /**
     * Whether a request is let go at a plan: no longer wanted or asked for too long ago, unless its real column has
     * come and waits to be read, which lets it go once read.
     */
    static boolean letGo(boolean unwanted, boolean tooOld, boolean waitingReal) {
        return !waitingReal && (unwanted || tooOld);
    }
}
