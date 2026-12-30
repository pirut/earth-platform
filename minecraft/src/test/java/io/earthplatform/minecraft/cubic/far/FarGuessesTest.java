package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

class FarGuessesTest {
    private static final class Held implements FarGuesses.Players {
        final LongOpenHashSet keys = new LongOpenHashSet();
        @Override public boolean holds(long key) { return keys.contains(key); }
        @Override public boolean awaited(long key) { return false; }
        @Override public int[] places() { return new int[] {0, 0}; }
    }

    private static final long KEY = Far.key(3, 0, 0);
    private int tick;

    /** Ticks until the column is to be made again, or -1 if it is not within {@code most}. */
    private int until(FarGuesses guesses, Held held, int most) {
        for (int i = 1; i <= most; i++) {
            guesses.begin(++tick, held, key -> {});
            long key = guesses.next(held, any -> true);
            guesses.ask(held, any -> true);
            if (key != FarSchedule.NONE) return i;
        }
        return -1;
    }

    @Test void oneThatCameOutDifferentWaitsNoLongerThanTheFirstWait() {
        var guesses = new FarGuesses();
        var held = new Held();
        held.keys.add(KEY);
        guesses.follow(KEY);
        for (int i = 0; i < 6; i++) {
            assertTrue(until(guesses, held, FarGuesses.LONGEST_WAIT + 200) > 0);
            guesses.same(KEY);
        }
        guesses.changed(KEY);
        int after = until(guesses, held, FarGuesses.LONGEST_WAIT);
        assertTrue(after >= FarGuesses.FIRST_WAIT && after <= FarGuesses.FIRST_WAIT + 5, "after " + after);
    }

    /** 18,000 near keys fail every time, two made a tick; a farther healthy one must still have its turn. */
    @Test void keysThatKeepFailingDoNotStarveAFartherHealthyOne() {
        var guesses = new FarGuesses();
        var held = new Held();
        long healthy = Far.key(3, 30_000, 0);
        for (int i = 0; i < 18_000; i++) {
            held.keys.add(Far.key(3, i, 0));
            guesses.follow(Far.key(3, i, 0));
        }
        held.keys.add(healthy);
        guesses.follow(healthy);
        boolean made = false;
        for (int i = 0; i < 60_000 && !made; i++) {
            guesses.begin(++tick, held, key -> {});
            for (int slot = 0; slot < 2 && !made; slot++) {
                long key = guesses.next(held, any -> true);
                if (key == healthy) made = true;
                else if (key != FarSchedule.NONE) guesses.failed(key);
            }
            guesses.ask(held, any -> true);
        }
        assertTrue(made);
    }

    /** The data of thousands is there and they wait to be made: a near one then goes in all the same, and first. */
    @Test void aFullReadyQueueStillTakesOneThatGoesBeforeItsLast() {
        var guesses = new FarGuesses();
        var held = new Held();
        for (int i = 1; i <= 6000; i++) {
            held.keys.add(Far.key(3, i, 0));
            guesses.follow(Far.key(3, i, 0));
        }
        for (int i = 0; i < 100; i++) {
            guesses.begin(++tick, held, key -> {});
            guesses.ask(held, any -> true);
        }
        held.keys.add(KEY);
        guesses.follow(KEY);
        for (int i = 0; i < 100; i++) {
            guesses.begin(++tick, held, key -> {});
            guesses.ask(held, any -> true);
        }
        guesses.begin(++tick, held, key -> {});
        assertEquals(KEY, guesses.next(held, any -> true));
    }

    @Test void aFewTooManyTakeThoseNobodyHoldsHoweverFarBackInTheQueue() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 5000;
        for (int i = 0; i < 6000; i++) {
            long key = Far.key(3, i, 0);
            held.keys.add(key);
            guesses.follow(key);
        }
        for (int i = 4500; i < 6000; i++) held.keys.remove(Far.key(3, i, 0));
        var dropped = new LongArrayList();
        for (int i = 0; i < 10; i++) guesses.begin(++tick, held, dropped::add);
        assertEquals(0, dropped.size(), "held ones dropped");
        assertEquals(4500, guesses.size());
    }

    /** Follows that many columns from {@code from} on; held, unheld, or dropped again and left in the queue. */
    private static int follow(FarGuesses guesses, Held held, int from, int count, String as) {
        for (int i = from; i < from + count; i++) {
            long key = Far.key(3, i, 0);
            if (!as.equals("unheld")) held.keys.add(key);
            guesses.follow(key);
            if (as.equals("dropped")) guesses.drop(key);
        }
        return from + count;
    }

    private void assertNoHeldOneGoes(FarGuesses guesses, Held held) {
        var dropped = new LongArrayList();
        for (int i = 0; i < 40; i++) guesses.begin(++tick, held, dropped::add);
        assertEquals(0, dropped.size(), "held ones dropped");
        assertEquals(guesses.most, guesses.size());
    }

    @Test void entriesAlreadyGoneDoNotCountAsAPassOfTheQueue() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 3000;
        int next = follow(guesses, held, 0, 10_000, "dropped");
        next = follow(guesses, held, next, 3000, "held");
        follow(guesses, held, next, 1000, "unheld");
        assertNoHeldOneGoes(guesses, held);
    }

    @Test void thoseTakenOutOnTheWayDoNotEndThePassEarly() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 4952;
        int next = follow(guesses, held, 0, 2048, "unheld");
        next = follow(guesses, held, next, 4952, "held");
        follow(guesses, held, next, 2000, "unheld");
        assertNoHeldOneGoes(guesses, held);
    }

    @Test void theCapReachedTheNextFewTooManyAreSearchedForAfresh() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 5000;
        int next = follow(guesses, held, 0, 5100, "held");
        for (int i = 0; i < 20 && guesses.size() > guesses.most; i++) guesses.begin(++tick, held, key -> {});
        assertEquals(5000, guesses.size(), "precondition");
        next = follow(guesses, held, next, 1, "held");
        follow(guesses, held, next, 1, "unheld");
        var dropped = new LongArrayList();
        guesses.begin(++tick, held, dropped::add);
        assertEquals(0, dropped.size(), "held ones dropped");
    }

    /** The real column of one of them goes out, one more joins and one is let go: the unheld one goes, no other. */
    private void deliveredToTheCapThenOneTooMany(FarGuesses guesses, Held held, int next, int letGo) {
        guesses.drop(Far.key(3, 1000, 0));
        assertEquals(guesses.most, guesses.size(), "precondition");
        follow(guesses, held, next, 1, "held");
        long unheld = Far.key(3, letGo, 0); // near, and farther back in the queue than the next tick looks
        held.keys.remove(unheld);
        assertNoHeldOneGoes(guesses, held);
        assertTrue(!guesses.follows(unheld), "the unheld one goes");
    }

    @Test void theCapReachedByADeliveryAfterAPassTheSearchStartsAfresh() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 2100;
        int next = follow(guesses, held, 0, 2101, "held");
        guesses.begin(++tick, held, key -> {});
        guesses.ask(held, any -> false); // brings the mark round, with no trim after it
        deliveredToTheCapThenOneTooMany(guesses, held, next, 10);
    }

    @Test void theCapReachedByADeliveryAMarkStillOnItsWayNoLongerCounts() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 4000;
        int next = follow(guesses, held, 0, 4001, "held");
        guesses.begin(++tick, held, key -> {});
        deliveredToTheCapThenOneTooMany(guesses, held, next, 500);
    }

    @Test void manyNobodyHoldsBehindAnOldMarkGoBeforeAnyHeldOne() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 5000;
        int next = follow(guesses, held, 0, 5001, "held");
        guesses.begin(++tick, held, key -> {});
        guesses.drop(Far.key(3, 1000, 0));
        follow(guesses, held, next, 4096, "unheld");
        assertNoHeldOneGoes(guesses, held);
    }

    @Test void aPassEndsThoughNewOnesKeepJoiningBehind() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 5000;
        int next = follow(guesses, held, 0, 6000, "held");
        int reached = 0, most = 0;
        for (int i = 0; i < 100; i++) {
            guesses.begin(++tick, held, key -> {});
            if (guesses.size() <= 5000) reached++;
            if (reached > 0) most = Math.max(most, guesses.size());
            next = follow(guesses, held, next, 10, "held");
        }
        assertTrue(reached > 10, "the cap is reached again and again: " + reached);
        assertTrue(most <= 5040, "over by more than what joins during a pass: " + most);
    }

    @Test void oneGivenUpOnWhileItWaitedToBeMadeLeavesTheReadyOnesWhole() {
        var guesses = new FarGuesses();
        var held = new Held();
        follow(guesses, held, 0, 6, "held");
        for (int i = 0; i < FarGuesses.TRIES - 1; i++) guesses.same(KEY);
        tick = FarGuesses.LONGEST_WAIT + 1;
        guesses.begin(tick, held, key -> {});
        guesses.ask(held, any -> true);
        assertEquals(6, guesses.readyCount(), "precondition");
        guesses.same(KEY); // its make from before ends now
        assertEquals(5, guesses.readyCount());
        guesses.follow(KEY);
        for (int i = 0; i < 6; i++) guesses.drop(Far.key(3, i, 0));
        assertEquals(0, guesses.readyCount());
    }

    @Test void pastTheCapAFewAreDroppedEachTickAndTheNearestStay() {
        var guesses = new FarGuesses();
        var held = new Held();
        guesses.most = 1000;
        for (int i = 0; i < 20_000; i++) {
            long key = Far.key(3, i * 7919 % 20_000, 0); // every column once, near and far mixed
            held.keys.add(key);
            guesses.follow(key);
        }
        var dropped = new LongArrayList();
        guesses.begin(++tick, held, dropped::add);
        assertTrue(dropped.size() > 0 && dropped.size() <= 4096, dropped.size() + " in one tick");
        for (int i = 0; i < 100 && guesses.size() > guesses.most; i++) guesses.begin(++tick, held, dropped::add);
        assertEquals(1000, guesses.size());
        for (int x = 0; x < 100; x++) assertTrue(guesses.follows(Far.key(3, x, 0)), "column " + x);
    }
}
