package io.earthplatform.minecraft.cubic.play;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HomeApproachTest {
    private static void waitFor(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Test void peripheralDataCanLagButDemandMustComplete() throws Exception {
        var started = new CountDownLatch(2);
        var required = new CountDownLatch(1);
        var nearby = new CountDownLatch(1);
        try (var a = new HomeApproach()) {
            var first = a.start(() -> { started.countDown(); waitFor(nearby); }, () -> {
                started.countDown(); waitFor(required); return new int[]{1,2};
            }, true);
            waitFor(started);
            assertFalse(first.isDone());
            assertSame(first, a.start(() -> fail(), () -> fail(), true));
            required.countDown();
            assertArrayEquals(new int[]{1,2}, first.get(2, TimeUnit.SECONDS));
            assertEquals(1, nearby.getCount());
        } finally { nearby.countDown(); }
    }

    @Test void retryNeverInventsGroundOrRepeatsAnActivePrefetch() throws Exception {
        var started = new CountDownLatch(1);
        var nearby = new CountDownLatch(1);
        var count = new AtomicInteger();
        try (var a = new HomeApproach()) {
            var first = a.start(() -> { count.incrementAndGet(); started.countDown(); waitFor(nearby); },
                    () -> { throw new IllegalStateException("missing elevation"); }, true);
            waitFor(started);
            assertThrows(ExecutionException.class, () -> first.get(2, TimeUnit.SECONDS));
            assertArrayEquals(new int[]{7,8}, a.start(count::incrementAndGet, () -> new int[]{7,8}, true).get(2, TimeUnit.SECONDS));
            assertEquals(1, count.get());
        } finally { nearby.countDown(); }
    }

    @Test void hostCanRequireSequentialPreparation() throws Exception {
        try (var a = new HomeApproach()) {
            var count = new AtomicInteger();
            int[] result = a.start(count::incrementAndGet, () -> new int[]{count.get()}, false).get(2, TimeUnit.SECONDS);
            assertEquals(1, result[0]);
            var missing = a.start(() -> {throw new IllegalStateException();}, () -> fail(), false);
            assertThrows(ExecutionException.class, () -> missing.get(2, TimeUnit.SECONDS));
        }
    }

    @Test void movingHomeAndDisconnectingRetireOldWork() throws Exception {
        var id = UUID.randomUUID();
        var block = new CountDownLatch(1);
        try (var a = new HomeApproach()) {
            var old = a.start(() -> {}, () -> {waitFor(block); return new int[]{1,1};}, true);
            var spot = a.scatter(id, () -> {waitFor(block); return null;});
            assertSame(spot, a.scatter(id, () -> fail()));
            a.forget(id);
            assertTrue(spot.isCancelled());
            assertNull(a.pending(id));
            a.scatter(id, () -> new HomeApproach.Spot(new int[]{7,8}, 1));
            a.reset();
            assertTrue(old.isCancelled());
            assertNull(a.pending(id));
            assertArrayEquals(new int[]{2,2}, a.start(() -> {}, () -> new int[]{2,2}, true).get(2, TimeUnit.SECONDS));
        } finally { block.countDown(); }
    }
}
