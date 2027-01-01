package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MemoryPressureTest {
    private static final long GB = 1L << 30, SECOND = 1_000_000_000L;
    private final List<String> said = new ArrayList<>();

    @BeforeEach
    @AfterEach
    void freshGame() { MemoryPressure.reset(); }

    /** Memory runs short: a whole collection left nine tenths of 4 GB in use. */
    private void runShort() {
        judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB).collected("G1 Old Generation", "System.gc()", (long) (3.6 * GB), 10, 0);
    }

    private MemoryPressure.Judge judge(MemoryPressure.Judge.Kind kind, long limit, long most) {
        return new MemoryPressure.Judge(kind, limit, most, said::add);
    }

    /** Looks twice a second for so long, as the watcher does, with nothing collected meanwhile. */
    private static void stand(MemoryPressure.Judge judge, long used, long pauses, long from, long to) {
        for (long half = 2 * from; half <= 2 * to; half++) judge.look(used, false, pauses, 0, half * SECOND / 2);
    }

    private static final String YOUNG = "G1 Young Generation", PAUSE = "G1 Evacuation Pause";

    /** Five collections in ten seconds, each of which leaves so much. */
    private static void fill(MemoryPressure.Judge judge, long left, long pauses, long from) {
        for (int i = 0; i < 5; i++) judge.collected(YOUNG, PAUSE, left, pauses, from * SECOND + i * 5 * SECOND / 2);
    }

    /** 2.3 GB in use and 3.7 GB of garbage from the travel before: the clock alone told the player that memory is short. */
    @Test
    void aGameThatStandsStillFullOfGarbageSaysNothing() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 7 * GB, 7 * GB);
        long full = 6026L << 20;
        stand(judge, full, 10, 0, 20);
        judge.collected(YOUNG, PAUSE, full, 10, 20 * SECOND);
        stand(judge, full, 10, 20, 90);
        assertFalse(MemoryPressure.high(), "one collection in a minute and a half: hardly anything is allocated");
        // The search ends, and nothing is collected that could take away what it found.
        stand(judge, full, 12, 90, 180);
        assertFalse(MemoryPressure.high());
        assertEquals(List.of(), said);
        assertFalse(MemoryPressure.firstShortage());
    }

    @Test
    void someCollectionsAboveTheMarkAreAReasonToBeCarefulButNotToSaySo() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 7 * GB, 7 * GB);
        long full = 6026L << 20;
        judge.look(full, false, 10, 0, 0);
        for (int i = 1; i <= MemoryPressure.COLLECTIONS_TO_SEARCH; i++) judge.collected(YOUNG, PAUSE, full, 10, i * SECOND);
        stand(judge, full, 10, 5, 29);
        assertFalse(MemoryPressure.high(), "not for half a minute yet");
        judge.look(full, false, 10, 0, 30 * SECOND);
        assertTrue(MemoryPressure.high());
        // A search ends: careful again after ten seconds and three collections, and still nothing is known.
        for (int i = 0; i < MemoryPressure.COLLECTIONS_TO_CLEAR; i++) judge.collected(YOUNG, PAUSE, full, 12, (31 + 2 * i) * SECOND);
        assertTrue(MemoryPressure.high());
        assertEquals(List.of(), said);
        assertFalse(MemoryPressure.firstShortage(), "the player is told nothing");
    }

    @Test
    void whatIsLeftOnceItsGarbageWasTakenAwayIsSaidOnce() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 7 * GB, 7 * GB);
        long left = 7 * GB * 85 / 100;
        judge.look(left, false, 10, 0, 0);
        for (int i = 0; i <= MemoryPressure.COLLECTIONS_TO_CLEAR; i++) {
            assertEquals(List.of(), said, "collection " + i);
            judge.collected(YOUNG, PAUSE, left, 12, (1 + i) * SECOND);
        }
        assertTrue(MemoryPressure.high());
        assertTrue(MemoryPressure.firstShortage());
        for (int i = 0; i < 20; i++) judge.collected(YOUNG, PAUSE, left, 14, (20 + i) * SECOND);
        assertEquals(1, said.size());
        assertTrue(said.get(0).contains("6092 of 7168 MB in long-lived use, after its garbage was taken away"), said.get(0));
    }

    /** The clearing began, and one collection got below the mark: what comes after it is new garbage. */
    @Test
    void aCollectionThatGotBelowTheMarkBeginsItAnew() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.look((long) (3.4 * GB), false, 10, 0, 0);
        for (int i = 0; i < 6; i++) judge.collected(YOUNG, PAUSE, (long) (3.4 * GB), 12, (1 + i) * SECOND);
        judge.collected(YOUNG, PAUSE, 3 * GB, 12, 8 * SECOND);
        for (int i = 0; i < 10; i++) judge.collected(YOUNG, PAUSE, (long) (3.4 * GB), 12, (9 + i) * SECOND);
        assertEquals(List.of(), said);
    }

    /** One collection with the reserve gone may have left garbage. Several in ten seconds, and nothing lower between them: that counts. */
    @Test
    void lessThanTheReserveFreeForTenSecondsIsAReasonToBeCareful() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 2 * GB, 2 * GB);
        for (int i = 0; i < 4; i++) judge.collected(YOUNG, PAUSE, 1600L << 20, 10, i * 5 * SECOND / 2);
        stand(judge, 1600L << 20, 10, 8, 9);
        assertFalse(MemoryPressure.high());
        judge.collected(YOUNG, PAUSE, 1600L << 20, 10, 10 * SECOND);
        assertTrue(MemoryPressure.high());
        assertEquals(List.of(), said, "that may be garbage");
        judge.collected("G1 Old Generation", "G1 Compaction Pause", 1600L << 20, 10, 11 * SECOND);
        assertEquals(1, said.size());
        assertTrue(said.get(0).contains("with little heap free"), said.get(0));
    }

    /** Ten seconds without a collection say nothing, and neither do many collections in one second. */
    @Test
    void itTakesBothTheTimeAndTheCollections() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.collected(YOUNG, PAUSE, (long) (3.6 * GB), 10, 0);
        for (int half = 1; half < 120; half++) judge.look((long) (3.6 * GB), true, 10, 1, half * SECOND / 2);
        assertFalse(MemoryPressure.high());
        MemoryPressure.reset();
        judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        for (int i = 0; i < 20; i++) judge.collected(YOUNG, PAUSE, (long) (3.6 * GB), 10, i * SECOND / 20);
        assertFalse(MemoryPressure.high());
    }

    /**
     * 25 seconds of a flight with 4 GB in the game, over New York: {milliseconds, MB left, pauses of G1's searches, whole heap}.
     * About 1.5 GB was really in use, as both whole collections show. It was careful all the time.
     */
    @Test
    void aRecordedFlightFullOfGarbageIsNoReason() {
        int[][] flight = {
            {156, 2301, 0, 0}, {2597, 3828, 0, 0}, {2985, 4074, 0, 0}, {3013, 4093, 0, 0}, {3342, 1434, 0, 1}, {6839, 3638, 0, 0}, {6851, 3640, 0, 0},
            {7252, 3575, 2, 0}, {7685, 3174, 2, 0}, {8534, 2821, 2, 0}, {9594, 2472, 2, 0}, {11244, 2117, 2, 0}, {14161, 1963, 2, 0},
            {15635, 2029, 2, 0}, {15687, 2033, 2, 0}, {17920, 1894, 4, 0}, {20685, 3344, 4, 0}, {20718, 3351, 4, 0}, {21710, 3396, 6, 0},
            {22810, 3580, 6, 0}, {23522, 3202, 6, 0}, {24553, 3852, 6, 0}, {25043, 3978, 6, 0}, {25277, 4029, 6, 0}, {25287, 4030, 6, 0},
            {25291, 4032, 6, 0}, {25575, 1527, 6, 1}};
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        for (int i = 0; i < flight.length; i++) {
            long left = (long) flight[i][1] << 20, now = flight[i][0] * 1_000_000L;
            judge.collected(flight[i][3] == 1 ? "G1 Old Generation" : YOUNG, flight[i][3] == 1 ? "G1 Compaction Pause" : PAUSE, left, flight[i][2], now);
            assertFalse(MemoryPressure.high(), "collection " + i);
            long next = i + 1 < flight.length ? flight[i + 1][0] * 1_000_000L : now;
            for (long at = now + SECOND / 2; at < next; at += SECOND / 2) {
                judge.look(left, MemoryPressure.reserveGone(left, 4 * GB, 4 * GB), flight[i][2], i, at);
                assertFalse(MemoryPressure.high(), "after collection " + i);
            }
        }
        assertEquals(List.of(), said);
    }

    /** Seen in a hosted run, "536 of 6144 MB in long-lived use, after a whole-heap collection", while the game closed. */
    @Test
    void aWholeCollectionThatLeavesNearlyNothingSaysNothing() {
        for (var kind : new MemoryPressure.Judge.Kind[] {MemoryPressure.Judge.Kind.G1, MemoryPressure.Judge.Kind.WHOLE, MemoryPressure.Judge.Kind.UNTOLD}) {
            MemoryPressure.Judge judge = judge(kind, 6 * GB, 6 * GB);
            String collector = kind == MemoryPressure.Judge.Kind.WHOLE ? "PS MarkSweep" : "G1 Old Generation";
            for (String cause : new String[] {"System.gc()", "Heap Dump Initiated GC", "Metadata GC Threshold", null}) judge.collected(collector, cause, 536L << 20, 10, SECOND);
            assertFalse(MemoryPressure.high(), kind.name());
        }
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 6 * GB, 6 * GB);
        judge.collected("G1 Old Generation", "G1 Compaction Pause", 536L << 20, 10, SECOND);
        assertFalse(MemoryPressure.high(), "an allocation failed, but only garbage was in its way");
        judge.collected("G1 Old Generation", "G1 Compaction Pause", (long) (4.2 * GB), 10, 2 * SECOND);
        assertTrue(MemoryPressure.high(), "an allocation failed with much in use");
        assertEquals(List.of(), said);
        assertFalse(MemoryPressure.firstShortage());
    }

    @Test
    void aFailedAllocationInAFullHeapIsSaidAtOnce() {
        judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB).collected("G1 Old Generation", "G1 Compaction Pause", (long) (3.5 * GB), 10, SECOND);
        assertTrue(MemoryPressure.firstShortage(), "the player is told");
        assertTrue(said.get(0).contains("after a whole-heap collection"), said.get(0));
    }

    /** 2.9 of 4 GB in use, 900 MB of it in caches: that they were trimmed is why little is in use, and they would fill again. */
    @Test
    void theRoomItsOwnTrimmingMadeDoesNotEndBeingCareful() {
        LruMap<Integer, Integer> cache = new LruMap<>(16);
        for (int i = 0; i < 64; i++) cache.putAndTrim(i, i, 64);
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        fill(judge, (long) (3.6 * GB), 10, 0);
        assertTrue(MemoryPressure.high());
        MemoryPressure.awaitShrink();
        assertEquals(16, cache.size(), "trimmed at once");
        for (int second = 11; second < 40; second++) {
            judge.collected(YOUNG, PAUSE, (long) (2.4 * GB), 12, second * SECOND);
            judge.look((long) (2.4 * GB), false, 12, second, second * SECOND + SECOND / 2);
            assertTrue(MemoryPressure.high(), "after " + second + " seconds");
            assertEquals(16, MemoryPressure.scaled(64), "the caches may not fill again yet");
        }
        judge.collected(YOUNG, PAUSE, (long) (2.4 * GB), 12, 40 * SECOND);
        assertFalse(MemoryPressure.high(), "half a minute without another sign");
        assertEquals(List.of(), said);
    }

    /** Three collections a second, each of which left so many MB, as {@link #collect} takes them. */
    private static int[][] quickly(int... left) {
        int[][] out = new int[left.length][];
        for (int i = 0; i < left.length; i++) out[i] = new int[] {i * 333, left[i]};
        return out;
    }

    /** Gives the judge young collections, as {milliseconds, MB left}, until the caches are small; what that one left, or 0 if they never were. */
    private static int collect(MemoryPressure.Judge judge, int[]... collections) {
        for (int[] one : collections) {
            judge.collected(YOUNG, PAUSE, (long) one[1] << 20, 0, one[0] * 1_000_000L);
            if (MemoryPressure.cachesSmall()) return one[1];
        }
        return 0;
    }

    /**
     * Loads of things in use, recorded in probes that ran out of memory when this was heard too late: the first collection that
     * finds the reserve gone must be heard. Garbage that arrives too makes some of them leave hardly more than the one before,
     * and others climb in small steps, or in so few that nothing but the reserve tells in time. What these heard of is no proof yet.
     */
    @Test
    void aHeapThatFillsWithThingsInUseIsHeardAtOnce() {
        record Load(long most, int heardAt, int[][] collections) {}
        for (Load load : List.of(
                // 900 of 1,000 MB in caches, 12 GB of garbage, and then four threads that each keep 16 MB every 50 ms.
                new Load(2 * GB, 1833, quickly(1001, 1445, 1833, 1979)),
                // 38 MB kept every 20 ms, a rise of 1.5 % with each collection.
                new Load(2 * GB, 1543, quickly(1357, 1388, 1419, 1450, 1481, 1512, 1543, 1574, 1605)),
                new Load(2 * GB, 1686, quickly(1001, 1153, 1340, 1527, 1686)),
                new Load(2 * GB, 1626, quickly(1001, 1080, 1179, 1286, 1399, 1520, 1626)),
                // Four threads, each with things in use and garbage in turns: +95 MB, and then nothing for two collections.
                new Load(4 * GB, 3626, quickly(2224, 2636, 2920, 3189, 3284, 3283, 3283, 3332, 3626, 3791, 3970, 4084)),
                // Much garbage at first, and then none: +101 and +96 MB.
                new Load(4 * GB, 3809, quickly(3185, 3286, 3382, 3551, 3809, 3991)),
                new Load(2 * GB, 1725, new int[][] {{0, 1281}, {1047, 1312}, {1311, 1350}, {1778, 1395}, {2078, 1441}, {2371, 1487}, {3865, 1725}}),
                // One thread: seconds between the collections.
                new Load(4 * GB, 3606, new int[][] {{0, 2002}, {3287, 2204}, {4996, 2322}, {7109, 2403}, {13536, 3115}, {15691, 3380}, {17311, 3606}}))) {
            MemoryPressure.reset();
            LruMap<Integer, Integer> cache = new LruMap<>(16);
            for (int i = 0; i < 64; i++) cache.putAndTrim(i, i, 64);
            assertEquals(load.heardAt, collect(judge(MemoryPressure.Judge.Kind.G1, load.most, load.most), load.collections));
            assertFalse(MemoryPressure.high(), "far terrain goes on at full strength");
            MemoryPressure.awaitShrink();
            assertEquals(16, cache.size(), "trimmed at once");
        }
        assertEquals(List.of(), said, "nobody is told yet");
    }

    /** Waves of garbage as recorded in flights with 4 and 8 GB. They look as such loads do, so the caches are trimmed, but no more. */
    @Test
    void aHeapThatFillsWithGarbageDoesNotSlowTheWorkers() {
        record Wave(long most, int heardAt, int[][] collections) {}
        for (Wave wave : List.of(
                new Wave(4 * GB, 3898, new int[][] {{0, 3104}, {883, 3898}, {924, 3902}, {1402, 3673}, {2421, 3301}, {3006, 3796}, {3383, 3942}, {3628, 3998}, {3828, 4038}, {3892, 4062}}),
                new Wave(8 * GB, 7863, new int[][] {{0, 3377}, {4577, 4797}, {5793, 4927}, {8634, 7863}, {8884, 8067}, {9026, 8175}}),
                // Four steps up, as a load makes them.
                new Wave(4 * GB, 3600, quickly(2000, 2400, 2800, 3200, 3600, 3900)))) {
            MemoryPressure.reset();
            assertEquals(wave.heardAt, collect(judge(MemoryPressure.Judge.Kind.G1, wave.most, wave.most), wave.collections));
            MemoryPressure.reset();
            MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, wave.most, wave.most);
            for (int[] one : wave.collections) {
                judge.collected(YOUNG, PAUSE, (long) one[1] << 20, 0, one[0] * 1_000_000L);
                assertFalse(MemoryPressure.high(), "after " + one[0] + " ms");
            }
        }
        MemoryPressure.reset();
        assertEquals(0, collect(judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB), quickly(2000, 2300, 2600, 2900, 3200, 3500)), "the reserve is still there");
        assertEquals(List.of(), said);
    }

    /**
     * 1,000 MB in use with 900 of it in caches, and 128 MB of things in use arriving a second: with an end at the first collection
     * that left little, the caches filled again beside them, and some runs with 2 GB ran out of memory.
     */
    @Test
    void theCachesStaySmallForHalfAMinuteAfterTheLastSign() {
        AtomicInteger trims = new AtomicInteger();
        MemoryPressure.Hook hook = MemoryPressure.keep(trims::incrementAndGet);
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 2 * GB, 2 * GB);
        judge.collected(YOUNG, PAUSE, 1833L << 20, 10, 0);
        for (int second = 1; second < 30; second++) {
            judge.collected(YOUNG, PAUSE, 900L << 20, 10, second * SECOND);
            judge.look(900L << 20, false, 10, second, second * SECOND + SECOND / 2);
            assertTrue(MemoryPressure.cachesSmall(), "after " + second + " seconds");
            assertEquals(16, MemoryPressure.scaled(64));
        }
        judge.collected(YOUNG, PAUSE, 900L << 20, 10, 30 * SECOND);
        assertFalse(MemoryPressure.cachesSmall());
        assertEquals(64, MemoryPressure.scaled(64));
        MemoryPressure.awaitShrink();
        assertEquals(1, trims.get());
        judge.collected(YOUNG, PAUSE, 1833L << 20, 10, 31 * SECOND);
        MemoryPressure.awaitShrink();
        assertEquals(2, trims.get(), "trimmed at the next sign too");
        assertFalse(MemoryPressure.high());
        java.lang.ref.Reference.reachabilityFence(hook);
        assertEquals(List.of(), said);
    }

    /** Each sign that may mean too little memory trims the caches at once; only what is known makes the game careful. */
    @Test
    void everySignTrimsTheCachesAtOnce() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.look((long) (3.6 * GB), true, 10, 0, 0);
        judge.look((long) (3.6 * GB), true, 10, 0, SECOND);
        assertFalse(MemoryPressure.cachesSmall(), "not for two seconds yet");
        judge.look((long) (3.6 * GB), true, 10, 0, 2 * SECOND);
        assertTrue(MemoryPressure.cachesSmall(), "nearly full for two seconds");
        for (int second = 3; second < 20; second++) judge.look((long) (3.6 * GB), true, 10, 0, second * SECOND);
        judge.look(2 * GB, false, 10, 0, 32 * SECOND);
        assertFalse(MemoryPressure.cachesSmall(), "said once without a collection, not at each look");

        MemoryPressure.reset();
        judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB).collected("G1 Old Generation", "G1 Compaction Pause", GB, 10, 0);
        assertTrue(MemoryPressure.cachesSmall(), "an allocation failed");

        MemoryPressure.reset();
        judge = judge(MemoryPressure.Judge.Kind.UNTOLD, 4 * GB, 4 * GB);
        for (int look = 0; look < MemoryPressure.LOOKS_HIGH; look++) {
            assertFalse(MemoryPressure.cachesSmall());
            judge.look((long) (3.4 * GB), false, -1, 0, look * SECOND / 2);
        }
        assertTrue(MemoryPressure.cachesSmall(), "two looks above the mark where nobody tells of the collections");
        assertFalse(MemoryPressure.high());
        assertEquals(List.of(), said);
    }

    /** 1.7 of 4 GB in use: garbage keeps most looks above the mark for leaving, but not the lowest one. */
    @Test
    void onceMemoryWasShortItTakesHalfAMinuteToo() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.collected("G1 Old Generation", "G1 Compaction Pause", (long) (3.6 * GB), 10, 0);
        assertEquals(1, said.size());
        judge.collected(YOUNG, PAUSE, (long) (2.4 * GB), 12, 5 * SECOND);
        stand(judge, 3 * GB, 12, 5, 29);
        assertTrue(MemoryPressure.high());
        stand(judge, 3 * GB, 12, 30, 30);
        assertFalse(MemoryPressure.high(), "3 GB again, but that is garbage since");
    }

    /** 1.7 of 4 GB in use, and garbage fills the rest every ten seconds: that is no reason to be careful. */
    @Test
    void aHeapThatFillsWithGarbageAgainAndAgainIsNoReason() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        for (int second = 0; second < 300; second += 10) {
            for (int i = 0; i < 6; i++) judge.collected(YOUNG, PAUSE, (long) (3.6 * GB), 10 + second, (second + i) * SECOND);
            assertFalse(MemoryPressure.high(), "at " + second);
            judge.collected(YOUNG, PAUSE, 2 * GB, 12 + second, (second + 8) * SECOND);
        }
        assertEquals(List.of(), said);
        // A calm minute, then the arrival at a new place where nothing lower comes again.
        stand(judge, 2 * GB, 400, 300, 360);
        fill(judge, (long) (3.6 * GB), 400, 361);
        assertTrue(MemoryPressure.high());
    }

    @Test
    void aCollectionOfAllThatLeavesTheHeapFullCountsWhateverWasSeenBefore() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.collected(YOUNG, PAUSE, (long) (3.6 * GB), 10, 0);
        judge.collected(YOUNG, PAUSE, 2 * GB, 12, 5 * SECOND);
        judge.collected("G1 Old Generation", "G1 Compaction Pause", (long) (3.4 * GB), 12, 10 * SECOND);
        assertEquals(1, said.size());
        judge.look(2 * GB, false, 12, 0, 39 * SECOND);
        assertTrue(MemoryPressure.high());
    }

    @Test
    void g1StaysCarefulWhileNothingShowsThatLessIsInUse() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        fill(judge, (long) (3.6 * GB), 10, 0);
        stand(judge, 3 * GB, 12, 11, 300);
        assertTrue(MemoryPressure.high());
    }

    /** Parallel, Serial, and the cycles of ZGC and Shenandoah: between two of them the heap fills with garbage. */
    @Test
    void collectorsOfTheWholeHeapAreJudgedByWhatTheLastOneLeft() {
        for (String collector : new String[] {"PS MarkSweep", "MarkSweepCompact", "ZGC Cycles", "ZGC Major Cycles", "Shenandoah Cycles"}) {
            MemoryPressure.reset();
            said.clear();
            MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.WHOLE, GB, 1536L << 20);
            for (int i = 0; i < 100; i++) judge.look(1000L << 20, true, -1, i, i * SECOND / 2);
            judge.collected("PS Scavenge", "Allocation Failure", 1000L << 20, -1, 50 * SECOND);
            assertFalse(MemoryPressure.high(), collector + ": full of garbage as a routine");
            judge.collected(collector, "Allocation Failure", 900L << 20, -1, 60 * SECOND);
            assertTrue(MemoryPressure.high(), collector);
            assertEquals(1, said.size(), collector);
            judge.collected(collector, "Allocation Failure", 400L << 20, -1, 70 * SECOND);
            for (int i = 141; i < 180; i++) judge.look(1000L << 20, true, -1, i, i * SECOND / 2);
            assertTrue(MemoryPressure.high(), collector);
            judge.look(1000L << 20, true, -1, 180, 90 * SECOND);
            assertFalse(MemoryPressure.high(), collector + ": 400 of 1024 MB in use, whatever fills the rest now");
        }
    }

    @Test
    void aCollectorNobodyTellsOfIsLookedAt() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.UNTOLD, 4 * GB, 4 * GB);
        stand(judge, (long) (3.4 * GB), -1, 0, 9);
        assertFalse(MemoryPressure.high(), "that may be garbage");
        stand(judge, (long) (3.4 * GB), -1, 10, 10);
        assertTrue(MemoryPressure.high());
        judge.look((long) (3.8 * GB), true, -1, 5, 11 * SECOND);
        judge.look((long) (3.8 * GB), true, -1, 5, 14 * SECOND);
        assertEquals(List.of(), said, "no collection yet");
        judge.look((long) (3.8 * GB), true, -1, 6, 15 * SECOND);
        assertEquals(1, said.size());
        judge.look(2 * GB, false, -1, 7, 16 * SECOND);
        assertTrue(MemoryPressure.high());
        judge.look(2 * GB, false, -1, 7, 45 * SECOND);
        assertFalse(MemoryPressure.high());
    }

    /** G1 found garbage and still takes it away, a little with each collection: that is not what is really in use. */
    @Test
    void whileCollectionsStillTakeGarbageAwayNothingIsSaid() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.look(3560L << 20, false, 10, 0, 0);
        int left = 3560;
        for (int i = 1; i <= 9; i++, left -= 31) judge.collected(YOUNG, PAUSE, (long) left << 20, 12, i * SECOND);
        assertEquals(List.of(), said, "eight collections after the search, and 3312 MB left of 3560");
        for (int i = 10; i <= 20; i++) judge.collected(YOUNG, PAUSE, 3300L << 20, 12, i * SECOND);
        assertEquals(1, said.size(), "nothing more to take away");
    }

    /** 1.3 of 4 GB in use, and the game lets go of so much that evacuations fail: each is a collection that takes nothing away. */
    @Test
    void withTheReserveGoneTheWholeCollectionTells() {
        for (int whole : new int[] {1323, 3700}) {
            MemoryPressure.reset();
            said.clear();
            MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
            judge.look(4095L << 20, false, 10, 0, 0);
            for (int i = 1; i <= 12; i++) judge.collected(YOUNG, PAUSE, 4095L << 20, 12, i * SECOND / 10);
            assertTrue(MemoryPressure.high());
            assertEquals(List.of(), said);
            judge.collected("G1 Old Generation", PAUSE, (long) whole << 20, 12, 2 * SECOND);
            assertEquals(whole == 3700 ? 1 : 0, said.size(), whole + " MB really in use");
        }
    }

    /** The ten seconds run from when little was last seen in use, and the looks between the collections see it too. */
    @Test
    void aFullHeapSlowsTheWorkersTenSecondsAfterLittleWasLastInUse() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.collected(YOUNG, PAUSE, (long) (3.6 * GB), 10, 0);
        stand(judge, 2 * GB, 12, 2, 32);
        for (int i = 0; i < 4; i++) judge.collected(YOUNG, PAUSE, (long) (3.8 * GB), 12, (34 + 2 * i) * SECOND);
        assertFalse(MemoryPressure.high());
        judge.collected(YOUNG, PAUSE, (long) (3.8 * GB), 12, 42 * SECOND);
        assertTrue(MemoryPressure.high());
    }

    @Test
    void anIdleHeapDoesNotPutOffTheEnd() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 7 * GB, 7 * GB);
        long full = 6026L << 20;
        judge.look(full, false, 10, 0, 0);
        for (int i = 1; i <= MemoryPressure.COLLECTIONS_TO_SEARCH; i++) judge.collected(YOUNG, PAUSE, full, 10, i * SECOND);
        stand(judge, full, 10, 5, 100);
        assertTrue(MemoryPressure.high());
        judge.collected(YOUNG, PAUSE, 3 * GB, 12, 101 * SECOND);
        assertFalse(MemoryPressure.high(), "the last sign with anything new in it came at 30 seconds");
    }

    /** The watcher read clock and heap, and a collection was told of before it came to say so. */
    @Test
    void anOlderLookUndoesNothingNewer() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        fill(judge, (long) (3.6 * GB), 10, 10);
        judge.look(2 * GB, false, 10, 0, 19 * SECOND);
        judge.look(3 * GB, false, 10, 0, 51 * SECOND);
        assertTrue(MemoryPressure.high(), "little was in use before the sign, not since");
        judge.look(2 * GB, false, 10, 0, 52 * SECOND);
        assertFalse(MemoryPressure.high());

        MemoryPressure.reset();
        judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        fill(judge, (long) (3.6 * GB), 10, 0);
        judge.collected(YOUNG, PAUSE, 2 * GB, 10, 12 * SECOND);
        judge.collected(YOUNG, PAUSE, (long) (3.6 * GB), 10, 11 * SECOND);
        judge.look(3 * GB, false, 10, 0, 39 * SECOND);
        assertTrue(MemoryPressure.high(), "half a minute from the last sign");
        judge.look(3 * GB, false, 10, 0, 40 * SECOND);
        assertFalse(MemoryPressure.high(), "the older collection was known to be garbage already");
    }

    /** Two threads look: the one that read the clock first may come second. */
    @Test
    void anOlderSignDoesNotShortenTheWait() {
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.G1, 4 * GB, 4 * GB);
        judge.collected("G1 Old Generation", "G1 Compaction Pause", (long) (3.6 * GB), 10, 20 * SECOND);
        judge.collected("G1 Old Generation", "G1 Compaction Pause", (long) (3.6 * GB), 10, 5 * SECOND);
        judge.look(2 * GB, false, 10, 0, 40 * SECOND);
        assertTrue(MemoryPressure.high());
        judge.look(2 * GB, false, 10, 0, 50 * SECOND);
        assertFalse(MemoryPressure.high());
    }

    /** Parallel and Serial: the long-lived heap is at most two thirds of all memory, and so is what must stay free. */
    @Test
    void sharesAreOfWhatTheLongLivedHeapMayGrowTo() {
        long old = 1365L << 20;
        MemoryPressure.Judge judge = judge(MemoryPressure.Judge.Kind.WHOLE, old, 2 * GB);
        judge.collected("PS MarkSweep", "Ergonomics", 1000L << 20, -1, 0);
        assertFalse(MemoryPressure.high());
        judge.collected("PS MarkSweep", "Ergonomics", 1240L << 20, -1, SECOND);
        assertTrue(said.get(0).contains("1240 of 2048 MB"), said.get(0));
        assertFalse(MemoryPressure.reserveGone(1000L << 20, old, 2 * GB), "a quarter of it, as of the heap");
        assertTrue(MemoryPressure.reserveGone(1030L << 20, old, 2 * GB));
    }

    @Test
    void theCauseTellsAFailedAllocationFromACollectionThatWasAskedFor() {
        for (String cause : new String[] {"G1 Compaction Pause", "G1 Evacuation Pause", "G1 Humongous Allocation", "Allocation Failure"})
            assertTrue(MemoryPressure.allocationFailed("G1 Old Generation", cause), cause);
        for (String cause : new String[] {"System.gc()", "Heap Dump Initiated GC", "Heap Inspection Initiated GC", "Metadata GC Threshold", "Diagnostic Command", null})
            assertFalse(MemoryPressure.allocationFailed("G1 Old Generation", cause), cause);
        assertFalse(MemoryPressure.allocationFailed("G1 Young Generation", "G1 Evacuation Pause"), "every young collection has this cause");
        assertFalse(MemoryPressure.allocationFailed("PS MarkSweep", "Allocation Failure"), "routine there");
    }

    @Test
    void cachesKeepAQuarterWhileMemoryIsShort() {
        assertEquals(1024, MemoryPressure.scaled(1024));
        runShort();
        assertTrue(MemoryPressure.cachesSmall());
        assertEquals(256, MemoryPressure.scaled(1024));
        assertEquals(2, MemoryPressure.scaled(4));
    }

    @Test
    void lruMapsTrimToTheSmallerSizeOnTheirNextPut() {
        LruMap<Integer, Integer> map = new LruMap<>(16);
        for (int i = 0; i < 64; i++) map.putAndTrim(i, i, 64);
        assertEquals(64, map.size());
        runShort();
        MemoryPressure.awaitShrink();
        assertEquals(16, map.size(), "already full caches drop when memory runs short, not on the next put");
        map.putAndTrim(64, 64, 64);
        assertEquals(16, map.size());
        assertTrue(map.containsKey(64), "keeps the newest");
    }

    @Test
    void oneTightLookIsNotYetShortUntilACollectionOrTwoSeconds() {
        MemoryPressure.TightSpan span = new MemoryPressure.TightSpan();
        assertFalse(span.update(true, 3, 0));
        assertFalse(span.update(true, 3, SECOND), "no collection yet, and not two seconds");
        assertTrue(span.update(true, 4, 2 * SECOND), "a collection ran and the heap is still full");
        MemoryPressure.TightSpan waited = new MemoryPressure.TightSpan();
        assertFalse(waited.update(true, 1, 0));
        assertTrue(waited.update(true, 1, MemoryPressure.TIGHT_WITHOUT_GC_NANOS));
        assertFalse(new MemoryPressure.TightSpan().update(false, 9, 0));
    }

    @Test
    void nearAFullHeapOnlyAFewHeavyPiecesRun() throws Exception {
        assertFalse(MemoryPressure.tight(), "tests do not watch the real heap");
        MemoryPressure.simulate(4 * GB - (1 << 20), 4 * GB);
        assertTrue(MemoryPressure.tight());
        AtomicInteger inside = new AtomicInteger();
        int extra = 4;
        CountDownLatch arrived = new CountDownLatch(MemoryPressure.HEAVY_WHEN_TIGHT + extra);
        CountDownLatch started = new CountDownLatch(MemoryPressure.HEAVY_WHEN_TIGHT);
        CountDownLatch release = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        try {
            for (int i = 0; i < MemoryPressure.HEAVY_WHEN_TIGHT + extra; i++) threads.add(Thread.ofPlatform().start(() -> {
                arrived.countDown();
                MemoryPressure.enterHeavy();
                try {
                    inside.incrementAndGet();
                    started.countDown();
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally { MemoryPressure.exitHeavy(); }
            }));
            assertTrue(arrived.await(2, TimeUnit.SECONDS));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            Thread.sleep(300);
            assertEquals(MemoryPressure.HEAVY_WHEN_TIGHT, inside.get());
            MemoryPressure.simulate(GB, 4 * GB);
            assertFalse(MemoryPressure.tight());
            long deadline = System.nanoTime() + 2 * SECOND;
            while (inside.get() < threads.size() && System.nanoTime() < deadline) Thread.sleep(20);
            assertEquals(threads.size(), inside.get(), "work resumes once the heap has room");
        } finally {
            release.countDown();
            MemoryPressure.simulate(GB, 4 * GB);
            for (Thread thread : threads) thread.join(2_000);
        }
    }

    @Test
    void shrinkCallbacksExecuteOffCallerThreadAndCoalesceConcurrentTriggers() throws Exception {
        Thread caller = Thread.currentThread();
        java.util.concurrent.atomic.AtomicReference<Thread> shrinkThread = new java.util.concurrent.atomic.AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MemoryPressure.Hook hook = MemoryPressure.keep(() -> {
            shrinkThread.set(Thread.currentThread());
            int run = runs.incrementAndGet();
            if (run == 1) {
                entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        });
        try {
            // Trigger as the GC notification listener does.
            runShort();
            assertTrue(entered.await(5, TimeUnit.SECONDS), "shrink hook runs asynchronously");
            assertNotNull(shrinkThread.get());
            assertNotSame(caller, shrinkThread.get(), "cache shrink must not run on caller/GC notification thread");
            assertTrue(shrinkThread.get().isDaemon(), "shrink thread must be a daemon");
            assertEquals(MemoryPressure.SHRINK_THREAD_NAME, shrinkThread.get().getName());
            assertEquals(Thread.NORM_PRIORITY, shrinkThread.get().getPriority(), "it must get its turn on a busy machine");

            // Fire many concurrent triggers while the first shrink is still running; they must coalesce
            // into exactly one follow-up run (2 callbacks total: initial + 1 coalesced follow-up).
            for (int i = 0; i < 25; i++) MemoryPressure.scheduleShrink();
            release.countDown();
            MemoryPressure.awaitShrink();
            assertEquals(2, runs.get(), "concurrent triggers must coalesce to exactly one follow-up run");
        } finally {
            release.countDown();
            // Keep hook reachable until the end of the test.
            assertNotNull(hook);
        }
    }

    @Test
    void concurrentG1MarkingCyclesAreNotTreatedAsEvacuatingCollections() {
        assertFalse(MemoryPressure.isEvacuatingCollector("G1 Concurrent GC"));
        assertTrue(MemoryPressure.isEvacuatingCollector("Shenandoah Cycles"), "one of these has collected all of the heap");
        assertFalse(MemoryPressure.isEvacuatingCollector("Shenandoah Pauses"));
        assertTrue(MemoryPressure.isEvacuatingCollector("G1 Young Generation"));
        assertTrue(MemoryPressure.isEvacuatingCollector("G1 Old Generation"));
        assertTrue(MemoryPressure.isEvacuatingCollector("PS Scavenge"));
        assertFalse(MemoryPressure.isEvacuatingAction("no GC"));
        assertFalse(MemoryPressure.isEvacuatingAction("end of concurrent cycle"));
        assertFalse(MemoryPressure.isEvacuatingAction("end of GC pause"));
        assertTrue(MemoryPressure.isEvacuatingAction("end of minor GC"));
        assertTrue(MemoryPressure.isEvacuatingAction("end of major GC"));
    }

    @Test
    void generationalZgcCyclesCountAsEvacuatingWhileZgcPausesDoNot() {
        assertTrue(MemoryPressure.isEvacuatingCollector("ZGC Cycles"));
        assertTrue(MemoryPressure.isEvacuatingCollector("ZGC Minor Cycles"));
        assertTrue(MemoryPressure.isEvacuatingCollector("ZGC Major Cycles"));
        assertFalse(MemoryPressure.isEvacuatingCollector("ZGC Pauses"));
        assertFalse(MemoryPressure.isEvacuatingCollector("ZGC Minor Pauses"));
        assertFalse(MemoryPressure.isEvacuatingCollector("ZGC Major Pauses"));
        assertTrue(MemoryPressure.isEvacuatingAction("end of major GC"));
        assertTrue(MemoryPressure.isEvacuatingAction("end of minor GC"));
        assertFalse(MemoryPressure.isEvacuatingAction("end of GC pause"));
    }

    @Test
    void childVirtualThreadsInheritParentHeavySlotWithoutSelfStallingWhenTight() throws Exception {
        MemoryPressure.simulate(4 * GB - (1 << 20), 4 * GB);
        assertTrue(MemoryPressure.tight());
        CountDownLatch allParentsHeld = new CountDownLatch(MemoryPressure.HEAVY_WHEN_TIGHT);
        CountDownLatch childrenDone = new CountDownLatch(MemoryPressure.HEAVY_WHEN_TIGHT);
        List<Thread> parents = new ArrayList<>();
        try {
            long startNanos = System.nanoTime();
            for (int i = 0; i < MemoryPressure.HEAVY_WHEN_TIGHT; i++) {
                parents.add(Thread.ofPlatform().start(() -> MemoryPressure.runHeavy(() -> {
                    allParentsHeld.countDown();
                    try {
                        allParentsHeld.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    // Spawn a child virtual thread that itself calls runHeavy() while all 4 global slots are held.
                    Runnable child = MemoryPressure.wrapChild(() -> MemoryPressure.runHeavy(childrenDone::countDown));
                    Thread vt = Thread.ofVirtual().start(child);
                    try { vt.join(2_000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                })));
            }
            assertTrue(childrenDone.await(2, TimeUnit.SECONDS), "wrapped child virtual threads must inherit parent heavy slot without 5 s self-stall");
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertTrue(elapsedMs < 2_000, "expected immediate completion without 5 s drip wait, took " + elapsedMs + " ms");
        } finally {
            MemoryPressure.simulate(GB, 4 * GB);
            for (Thread parent : parents) parent.join(2_000);
        }
    }
}
