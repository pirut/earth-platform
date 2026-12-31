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

    private void look(double gb, boolean stays, boolean wholeHeap, long seconds) {
        look(gb, stays, wholeHeap, false, seconds);
    }

    private void look(double gb, boolean stays, boolean wholeHeap, boolean sustainedTight, long seconds) {
        MemoryPressure.looked((long) (gb * GB), 4 * GB, 4 * GB, stays, wholeHeap, sustainedTight, seconds * SECOND, said::add);
    }

    @Test
    void aCollectionAfterAFailedAllocationCountsAtOnceHoweverMuchItFreed() {
        MemoryPressure.ranOut((long) (1.2 * GB), 4 * GB, 4 * GB, SECOND, said::add);
        assertTrue(MemoryPressure.high());
        assertTrue(MemoryPressure.firstShortage(), "the player is told");
        assertEquals(1, said.size());
        assertTrue(said.get(0).contains("after a whole-heap collection"), said.get(0));
        look(1.2, false, false, 32);
        assertFalse(MemoryPressure.high(), "over once it has not come back for a while");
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
        look(3.6, true, false, 1);
        assertEquals(256, MemoryPressure.scaled(1024));
        assertEquals(2, MemoryPressure.scaled(4));
    }

    @Test
    void aWholeHeapCollectionThatLeavesMuchRoomIsNotShort() {
        look(1.4, false, true, 1);
        assertFalse(MemoryPressure.high(), "a third in use after everything was collected, as when a tool asked for it");
        look(2.5, false, true, 2);
        assertFalse(MemoryPressure.high());
        assertEquals(List.of(), said);
        assertFalse(MemoryPressure.firstShortage(), "the player is not told that the game may crash");
        look(3.1, false, true, 3);
        assertFalse(MemoryPressure.high(), "routine for a collector that lets the long-lived heap fill up before it collects");
        look(3.3, false, true, 4);
        assertTrue(MemoryPressure.high(), "what is left after a whole collection is in use, and that is over 80%");
        assertTrue(said.get(0).contains("after a whole-heap collection"));
    }

    @Test
    void aboveTheMarkCountsOnlyOnceItsGarbageWasTakenAway() {
        MemoryPressure.HighSpan span = new MemoryPressure.HighSpan();
        // The search under way when the mark was passed may end with its cleanup: only a second pause is a whole one.
        assertFalse(span.update(true, 7, 100, 0));
        assertFalse(span.update(true, 7, 300, 0), "young collections take no garbage from the long-lived heap by themselves");
        assertFalse(span.update(true, 8, 310, 0));
        assertFalse(span.update(true, 9, 320, 0), "found, but not taken away yet");
        assertFalse(span.update(true, 9, 320 + MemoryPressure.COLLECTIONS_TO_CLEAR - 1, 0));
        assertTrue(span.update(true, 9, 320 + MemoryPressure.COLLECTIONS_TO_CLEAR, 0), "still above it: all that is in use");
        assertTrue(span.update(true, 9, 400, 0));
        assertFalse(span.update(false, 11, 401, 0));
        assertFalse(span.update(true, 11, 500, 0), "begins anew");
        assertFalse(span.update(true, 11, 600, 0));
    }

    @Test
    void aSearchThatIsNotFollowedByCollectionsHasAnEnd() {
        MemoryPressure.HighSpan span = new MemoryPressure.HighSpan();
        assertFalse(span.update(true, 7, 100, 0));
        assertFalse(span.update(true, 9, 100, SECOND), "found");
        assertFalse(span.update(true, 9, 101, SECOND + MemoryPressure.CLEAR_NANOS - 1));
        assertTrue(span.update(true, 9, 101, SECOND + MemoryPressure.CLEAR_NANOS), "nearly all in use: G1 hardly collects any more");
    }

    @Test
    void withoutAnySearchTheMarkCountsAfterHalfAMinute() {
        MemoryPressure.HighSpan span = new MemoryPressure.HighSpan();
        assertFalse(span.update(true, 7, 100, 0));
        assertFalse(span.update(true, 7, 100, SECOND));
        assertFalse(span.update(true, 8, 900, MemoryPressure.SEARCH_NANOS - 1), "one search may have been under way");
        assertTrue(span.update(true, 8, 900, MemoryPressure.SEARCH_NANOS));
        assertFalse(span.update(false, 8, 900, 40 * SECOND));
        assertFalse(span.update(true, 8, 900, 41 * SECOND), "begins anew");
    }

    /** Parallel and Serial: the long-lived heap is at most two thirds of all memory. */
    @Test
    void shareIsOfWhatTheLongLivedHeapMayGrowTo() {
        long old = (long) (1.33 * GB);
        MemoryPressure.looked((long) (1.0 * GB), old, 2 * GB, false, true, false, 0, said::add);
        assertFalse(MemoryPressure.high());
        MemoryPressure.looked((long) (1.2 * GB), old, 2 * GB, false, true, false, SECOND, said::add);
        assertTrue(MemoryPressure.high(), "nine tenths of it in use, though only six of all memory");
        assertTrue(said.get(0).contains("1228 of 2048 MB"), said.get(0));
        MemoryPressure.looked((long) (1.0 * GB), old, 2 * GB, false, false, false, 40 * SECOND, said::add);
        assertTrue(MemoryPressure.high(), "half of all memory, but three quarters of what it may grow to");
        MemoryPressure.looked((long) (0.8 * GB), old, 2 * GB, false, false, false, 80 * SECOND, said::add);
        assertFalse(MemoryPressure.high());
    }

    @Test
    void aCollectorThatDoesNotTellOfItsSearchesCountsAfterTwoLooks() {
        MemoryPressure.HighSpan span = new MemoryPressure.HighSpan();
        assertFalse(span.update(true, -1, 0, 0), "one look above may be a collection running late");
        assertTrue(span.update(true, -1, 0, 0));
        assertFalse(span.update(false, -1, 0, 0));
        assertFalse(span.update(true, -1, 0, 0));
    }

    @Test
    void staysShortUntilWellBelowForHalfAMinute() {
        look(3.6, true, false, 0);
        look(2.0, false, false, 10);
        assertTrue(MemoryPressure.high(), "G1's saw-tooth dips do not end it at once");
        look(3.0, false, false, 20);
        look(2.0, false, false, 49);
        assertTrue(MemoryPressure.high(), "75% is between the marks, so the half minute counts from there");
        look(2.0, false, false, 51);
        assertFalse(MemoryPressure.high());
        assertEquals(4096, MemoryPressure.mostMib());
    }

    @Test
    void tellsThePlayerAndTheLogOnlyTheFirstTime() {
        look(3.6, true, false, 0);
        assertTrue(MemoryPressure.firstShortage());
        assertFalse(MemoryPressure.firstShortage());
        look(2.0, false, false, 40);
        assertFalse(MemoryPressure.high());
        look(3.6, true, false, 50);
        assertTrue(MemoryPressure.high());
        assertFalse(MemoryPressure.firstShortage(), "told once a game");
        assertEquals(1, said.size());
    }

    @Test
    void lruMapsTrimToTheSmallerSizeOnTheirNextPut() {
        LruMap<Integer, Integer> map = new LruMap<>(16);
        for (int i = 0; i < 64; i++) map.putAndTrim(i, i, 64);
        assertEquals(64, map.size());
        look(3.6, true, false, 0);
        MemoryPressure.awaitShrink();
        assertEquals(16, map.size(), "already full caches drop when memory runs short, not on the next put");
        map.putAndTrim(64, 64, 64);
        assertEquals(16, map.size());
        assertTrue(map.containsKey(64), "keeps the newest");
    }

    @Test
    void aCollectionThatLeavesNoReserveCountsAsShort() {
        assertFalse(MemoryPressure.liveSetShort(2 * GB, 4 * GB));
        assertTrue(MemoryPressure.liveSetShort(4 * GB - (400L << 20), 4 * GB), "under the 512 MB reserve");
        look(3.6, false, false, true, 0);
        assertTrue(MemoryPressure.high());
        assertEquals(1, said.size());
        assertTrue(said.get(0).contains("little heap free"));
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
            // Trigger via looked() (same entry point as GC notification listener).
            look(3.6, false, false, true, 0);
            assertTrue(entered.await(5, TimeUnit.SECONDS), "shrink hook runs asynchronously");
            assertNotNull(shrinkThread.get());
            assertNotSame(caller, shrinkThread.get(), "cache shrink must not run on caller/GC notification thread");
            assertTrue(shrinkThread.get().isDaemon(), "shrink thread must be a daemon");
            assertEquals(MemoryPressure.SHRINK_THREAD_NAME, shrinkThread.get().getName());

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
        assertFalse(MemoryPressure.isEvacuatingCollector("Shenandoah Cycles"));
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
