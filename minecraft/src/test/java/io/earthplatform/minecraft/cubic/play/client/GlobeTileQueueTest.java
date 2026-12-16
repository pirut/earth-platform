package io.earthplatform.minecraft.cubic.play.client;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GlobeTileQueueTest {
    @Test void demandIsBoundedAndCloseRejectsEvenUninterruptibleLateCompletions() throws Exception {
        CountDownLatch started = new CountDownLatch(2), release = new CountDownLatch(1), exited = new CountDownLatch(2);
        AtomicInteger count = new AtomicInteger();
        var queue = new GlobeTileQueue<Integer>(2,4,key -> {
            count.incrementAndGet(); started.countDown();
            while (release.getCount()>0) {
                try { release.await(); } catch (InterruptedException ignored) { /* Deliberately stubborn source. */ }
            }
            exited.countDown();
            return new GlobeTileQueue.Result<>((int) key,false);
        });
        try {
            queue.want(List.of(1L,2L,3L,4L,5L,6L));
            assertTrue(started.await(5,TimeUnit.SECONDS));
            assertEquals(4,queue.pending());
            assertNull(queue.get(1));
            queue.close();
            release.countDown();
            assertTrue(exited.await(5,TimeUnit.SECONDS));
            assertNull(queue.get(1));
            assertEquals(0,queue.pending());
            queue.want(List.of(7L));
            assertEquals(2,count.get());
            assertFalse(queue.takeChanged());
        } finally { release.countDown(); queue.close(); }
    }

    @Test void completedPixelsAreSharedAndNewLayerCannotSeeOldPixels() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        try (var old = new GlobeTileQueue<Integer>(1,4,key -> { done.countDown(); return new GlobeTileQueue.Result<>(10,false); })) {
            old.want(List.of(1L));
            assertTrue(done.await(5,TimeUnit.SECONDS));
            awaitReady(old,1);
            assertEquals(10,old.get(1));
            old.close();
            try (var next = new GlobeTileQueue<Integer>(1,4,key -> new GlobeTileQueue.Result<>(20,true))) {
                assertNull(next.get(1));
                next.want(List.of(1L));
                awaitReady(next,1);
                assertEquals(20,next.get(1));
                assertTrue(next.unreachable());
                assertTrue(next.takeChanged());
                assertFalse(next.takeChanged());
            }
        }
    }

    private static void awaitReady(GlobeTileQueue<?> queue, long key) throws InterruptedException {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (queue.get(key)==null && System.nanoTime()<deadline) Thread.sleep(1);
        assertNotNull(queue.get(key));
    }
}
