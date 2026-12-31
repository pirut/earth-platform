package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ThreadTilesTest {
    private static final long MOST = 1L << 40;

    /** Other tests' sources live on in this process: what they hold is let go first, so that only these blocks count. */
    @BeforeEach
    @AfterEach
    void empty() { ThreadTiles.sweep(-1, 0); }

    @Test
    void aThreadKeepsTheBlocksItReadLast() {
        ThreadTiles<byte[]> tiles = new ThreadTiles<>(2);
        byte[] one = {1}, two = {2}, three = {3};
        assertNull(tiles.mine().get(1));
        tiles.mine().put(1, one);
        tiles.mine().put(2, two);
        assertSame(one, tiles.mine().get(1));
        tiles.mine().put(3, three);
        assertNull(tiles.mine().get(2), "the slot after the one read last");
        assertSame(one, tiles.mine().get(1));
        assertSame(three, tiles.mine().get(3));
    }

    @Test
    void readersWithASlotForEachKey() {
        ThreadTiles<byte[]> tiles = new ThreadTiles<>(4);
        byte[] one = {1};
        tiles.mine().put(3, 17, one);
        assertSame(one, tiles.mine().get(3, 17));
        assertNull(tiles.mine().get(3, 18));
        assertNull(tiles.mine().get(2, 17));
    }

    /** The far terrain's threads after a travel: idle, and before this each with blocks of the place left behind. */
    @Test
    void idleThreadsLetGoAndOnesAtWorkDoNot() throws Exception {
        ThreadTiles<float[]> tiles = new ThreadTiles<>(8);
        CountDownLatch read = new CountDownLatch(20), leave = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                int key = i;
                threads.add(Thread.ofPlatform().daemon().start(() -> {
                    tiles.mine().put(key, new float[1000]);
                    read.countDown();
                    try { leave.await(); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                }));
            }
            read.await();
            float[] here = new float[1000];
            tiles.mine().put(100, here);
            assertEquals(21 * 4016, ThreadTiles.sweep(ThreadTiles.KEEP_TICKS, MOST));
            for (int i = 0; i <= ThreadTiles.KEEP_TICKS; i++) {
                ThreadTiles.tick();
                assertSame(here, tiles.mine().get(100));
            }
            assertEquals(4016, ThreadTiles.sweep(ThreadTiles.KEEP_TICKS, MOST));
            assertNull(tiles.held(7));
            assertSame(here, tiles.held(100));
        } finally {
            leave.countDown();
            for (Thread thread : threads) thread.join();
        }
    }

    @Test
    void staysWithinItsBytesLettingTheOldestGoFirst() {
        ThreadTiles<byte[]> tiles = new ThreadTiles<>(8);
        for (int i = 0; i < 4; i++) {
            tiles.mine().put(i, new byte[984]);
            ThreadTiles.sweep(100, MOST);
            if (i < 3) advance();
        }
        assertEquals(2000, ThreadTiles.sweep(100, 2500));
        assertNull(tiles.held(0));
        assertNull(tiles.held(1));
        assertNotNull(tiles.held(2));
        assertNotNull(tiles.held(3));
    }

    /** A tick with nothing let go, as {@link #empty} left nothing old and the blocks here are younger than the limit. */
    private static void advance() { ThreadTiles.tick(); }

    @Test
    void aBlockSeveralThreadsHaveCountsOnce() {
        ThreadTiles<byte[]> tiles = new ThreadTiles<>(8);
        byte[] shared = new byte[984];
        tiles.mine().put(5, shared);
        ThreadTiles.Slots<byte[]> other = tiles.slots();
        other.put(5, shared);
        assertEquals(1000, ThreadTiles.sweep(100, 1500));
        assertSame(shared, other.get(5));
        assertSame(shared, tiles.mine().get(5));
    }

    /** Readers renew a block's age while the sweep sorts by it. */
    @Test
    void threadsAtWorkDoNotUpsetTheSweep() throws Exception {
        ThreadTiles<byte[]> tiles = new ThreadTiles<>(8);
        AtomicBoolean stop = new AtomicBoolean();
        List<Thread> threads = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                int seed = i;
                threads.add(Thread.ofPlatform().daemon().start(() -> {
                    List<ThreadTiles.Slots<byte[]>> many = new ArrayList<>();
                    for (int j = 0; j < 1000; j++) many.add(tiles.slots());
                    Random random = new Random(seed);
                    while (!stop.get()) {
                        ThreadTiles.Slots<byte[]> slots = many.get(random.nextInt(1000));
                        int slot = random.nextInt(8);
                        if (slots.get(slot, slot) == null) slots.put(slot, slot, new byte[84]);
                    }
                }));
            }
            for (int i = 0; i < 250; i++) {
                ThreadTiles.tick();
                assertTrue(ThreadTiles.sweep(100, 3_000_000) <= 3_000_000);
            }
        } finally {
            stop.set(true);
            for (Thread thread : threads) thread.join();
        }
    }

    @Test
    void whileMemoryIsShortABlockReadJustBeforeStays() {
        ThreadTiles<byte[]> tiles = new ThreadTiles<>(8);
        byte[] here = {1};
        tiles.mine().put(1, here);
        MemoryPressureTestBridge.triggerHigh();
        try {
            MemoryPressureTestBridge.awaitShrinks();
            for (int i = 0; i < 3; i++) {
                ThreadTiles.tick();
                assertSame(here, tiles.mine().get(1));
            }
            ThreadTiles.tick();
            ThreadTiles.tick();
            assertNull(tiles.mine().get(1), "not read for a whole tick");
        } finally { MemoryPressureTestBridge.reset(); }
    }

    /** A thread keeps its slots of a source after everyone else has forgotten the source. */
    @Test
    void aSourceThatIsGoneLeavesNoBlocksInIdleThreads() throws Exception {
        List<WeakReference<byte[]>> blocks = new CopyOnWriteArrayList<>();
        CountDownLatch read = new CountDownLatch(8), leave = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        try {
            WeakReference<ThreadTiles<byte[]>> source = abandoned(blocks, read, leave, threads);
            read.await();
            for (int i = 0; i < 50 && source.get() != null; i++) { System.gc(); Thread.sleep(20); }
            assertNull(source.get(), "the source is gone");
            for (int i = 0; i <= ThreadTiles.KEEP_TICKS; i++) ThreadTiles.tick();
            for (int i = 0; i < 50 && blocks.stream().anyMatch(block -> block.get() != null); i++) { System.gc(); Thread.sleep(20); }
            assertEquals(64, blocks.size());
            assertEquals(0, blocks.stream().filter(block -> block.get() != null).count());
        } finally {
            leave.countDown();
            for (Thread thread : threads) thread.join();
        }
    }

    private static WeakReference<ThreadTiles<byte[]>> abandoned(List<WeakReference<byte[]>> blocks, CountDownLatch read, CountDownLatch leave, List<Thread> threads) {
        AtomicReference<ThreadTiles<byte[]>> tiles = new AtomicReference<>(new ThreadTiles<>(8));
        WeakReference<ThreadTiles<byte[]>> source = new WeakReference<>(tiles.get());
        CountDownLatch filled = new CountDownLatch(8);
        for (int i = 0; i < 8; i++) threads.add(Thread.ofPlatform().daemon().start(() -> {
            for (int key = 0; key < 8; key++) {
                byte[] block = new byte[1000];
                tiles.get().mine().put(key, block);
                blocks.add(new WeakReference<>(block));
            }
            filled.countDown();
            try {
                filled.await();
                tiles.set(null);
                read.countDown();
                leave.await();
            } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
        }));
        return source;
    }

    @Test
    void theLimitFollowsTheMemoryAndFallsWhileItIsShort() {
        long usual = ThreadTiles.most();
        assertTrue(usual >= 64L << 20 && usual <= 512L << 20);
        MemoryPressureTestBridge.triggerHigh();
        try { assertEquals(usual / 4, ThreadTiles.most()); }
        finally { MemoryPressureTestBridge.reset(); }
    }
}
