package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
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

    @Test
    void theLimitFollowsTheMemoryAndFallsWhileItIsShort() {
        long usual = ThreadTiles.most();
        assertTrue(usual >= 64L << 20 && usual <= 512L << 20);
        MemoryPressureTestBridge.triggerHigh();
        try { assertEquals(usual / 4, ThreadTiles.most()); }
        finally { MemoryPressureTestBridge.reset(); }
    }
}
