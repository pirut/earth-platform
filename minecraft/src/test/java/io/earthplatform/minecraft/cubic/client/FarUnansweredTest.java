package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.function.LongPredicate;
import org.junit.jupiter.api.Test;

class FarUnansweredTest {
    private static final int WINDOW = 512;

    /** One window's worth: plans, asks, gets what comes and lets the rest go. */
    private static int round(LongArrayList plan, FarUnanswered unanswered, LongOpenHashSet here, LongPredicate comes) {
        LongArrayList keys = new LongArrayList();
        unanswered.next(plan, 0, WINDOW, WINDOW, new LongOpenHashSet(), here::contains, keys);
        for (long key : keys) {
            if (comes.test(key)) {
                here.add(key);
                unanswered.answered(key);
            } else unanswered.missed(key);
        }
        return keys.size();
    }

    private static LongArrayList plan(int count) {
        LongArrayList plan = new LongArrayList();
        for (int i = 0; i < count; i++) plan.add(i);
        return plan;
    }

    @Test void columnsThatNeverComeDoNotKeepTheOnesBehindThemFromBeingAsked() {
        var plan = plan(5000);
        var here = new LongOpenHashSet();
        var unanswered = new FarUnanswered();
        for (int i = 0; i < 40; i++) round(plan, unanswered, here, key -> key >= 2000);
        assertEquals(3000, here.size());
    }

    /** All unanswered once; then the data comes for all but the first of the plan. */
    @Test void unansweredOnesTakeTurnsSoTheRecoveredBehindFailingOnesStillCome() {
        var plan = plan(2000);
        var here = new LongOpenHashSet();
        var unanswered = new FarUnanswered();
        for (long key : plan) unanswered.missed(key);
        for (int i = 0; i < 20; i++) assertTrue(round(plan, unanswered, here, key -> key >= 256) <= WINDOW / 2);
        assertEquals(2000 - 256, here.size());
    }

    private static LongArrayList asked(FarUnanswered unanswered, LongArrayList plan, int window, LongOpenHashSet requested) {
        LongArrayList keys = new LongArrayList();
        unanswered.next(plan, 0, window - requested.size(), window, requested, requested::contains, keys);
        return keys;
    }

    @Test void theShareCountsWhatIsAlreadyAskedAndKeysNoLongerPlannedTakeNoTurn() {
        var unanswered = new FarUnanswered();
        for (long key = 1; key <= 4; key++) unanswered.missed(key);
        var requested = new LongOpenHashSet(new long[] {1});
        var plan = LongArrayList.of(1, 2, 3, 4, 9, 10);
        assertEquals(LongArrayList.of(2, 9, 10), asked(unanswered, plan, 4, requested), "one more of them, and fresh ones");
        unanswered.planned(LongArrayList.of(3, 4), requested);
        assertEquals(3, unanswered.size(), "the one asked for is kept, the one the plan left out is not");
    }

    /** A server only slow: what it missed once, however it came to be noted, goes in the plan's order. */
    @Test void fewestMissesGoFirstAndAmongThoseThePlansOrder() {
        var unanswered = new FarUnanswered();
        for (long key : new long[] {7, 3, 5, 1}) unanswered.missed(key);
        unanswered.missed(1);
        var plan = LongArrayList.of(1, 3, 5, 7);
        unanswered.planned(plan, new LongOpenHashSet());
        assertEquals(LongArrayList.of(3, 5, 7), asked(unanswered, plan, 6, new LongOpenHashSet()));
        unanswered.answered(3);
        unanswered.answered(5);
        assertEquals(LongArrayList.of(7, 1, 3, 5), asked(unanswered, plan, 4, new LongOpenHashSet()), "the unanswered first");
    }

    /** {@code chunks3.far.inFlight=1}: neither the retries nor the fresh keys are shut out. */
    @Test void aWindowOfOneTakesTurns() {
        var unanswered = new FarUnanswered();
        unanswered.missed(1);
        var plan = LongArrayList.of(1, 2, 3, 4);
        var here = new LongLinkedOpenHashSet();
        var got = new LongArrayList();
        for (int i = 0; i < 6; i++) {
            LongArrayList keys = new LongArrayList();
            unanswered.next(plan, 0, 1, 1, new LongOpenHashSet(), here::contains, keys);
            assertEquals(1, keys.size());
            long key = keys.getLong(0);
            got.add(key);
            if (key == 1) unanswered.missed(key);
            else here.add(key);
        }
        assertEquals(LongArrayList.of(1, 2, 1, 3, 1, 4), got);
    }

    @Test void aRefusedColumnAndOneLetGoForTimeCountAsUnanswered() {
        var link = new FarRequestLink(() -> false, forget -> {});
        var requested = new Long2IntOpenHashMap();
        var missed = new LongArrayList();
        requested.put(1L, 0);
        requested.put(2L, 0);
        requested.put(3L, 500);
        link.refused(new CubePayloads.FarRefused(new long[] {3}, new long[0]));
        link.readRefusals(requested, new Long2IntOpenHashMap(), key -> false, missed::add);
        assertEquals(LongArrayList.of(3), missed);
        missed.clear();
        link.planned(requested, new Long2IntOpenHashMap(), key -> key == 2, key -> false, key -> false, 500, 200, key -> {}, missed::add);
        assertEquals(LongArrayList.of(1), missed, "the one no longer wanted is not");
    }
}
