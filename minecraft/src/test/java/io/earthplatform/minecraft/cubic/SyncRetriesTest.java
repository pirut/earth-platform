package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.minecraft.util.thread.BlockableEventLoop;
import org.junit.jupiter.api.Test;

/** The bounded tries after the first of a synchronous load whose generator asked to be asked again. */
class SyncRetriesTest {
    private static final long KEY = CubeKey.pack(3, 4, 5), OTHER = CubeKey.pack(3, 5, 5);

    /** The server's task loop, run by the test thread. */
    private static final class Loop extends BlockableEventLoop<Runnable> {
        private final Thread thread = Thread.currentThread();
        Loop() { super("test server"); }
        @Override protected Runnable wrapRunnable(Runnable runnable) { return runnable; }
        @Override protected boolean shouldRun(Runnable runnable) { return true; }
        @Override protected Thread getRunningThread() { return thread; }
    }

    private static final class Again extends RuntimeException { Again() { super("still loading"); } }

    /** A world whose load makes a cube, and tries it again as {@link ServerCubeWorld#loadNow} does. */
    private static class World implements SyncRetries.Host<Object> {
        final Loop server = new Loop();
        final List<String> log = new ArrayList<>();
        final Map<Long, Object> cubes = new HashMap<>();
        final List<Long> gaveUp = new ArrayList<>();
        final List<Object> adopted = new ArrayList<>();
        final Set<CompletableFuture<Object>> running = new HashSet<>();
        int calls, again;
        boolean closing;
        /** A clock moved by hand, or the real one. */
        long now = -1;
        final SyncRetries.Allowance time;
        final SyncRetries<Object> retries;

        World(int again, boolean byHand) {
            this.again = again;
            if (byHand) now = 0;
            time = new SyncRetries.Allowance(() -> now < 0 ? System.nanoTime() : now, log::add);
            retries = new SyncRetries<>(time, this);
        }

        /** Another world of the same server. */
        World(World other) {
            this.again = Integer.MAX_VALUE;
            time = other.time;
            retries = new SyncRetries<>(time, this);
        }

        Object generate(long key) {
            calls++;
            return again-- > 0 ? new IllegalStateException("wrapped", new Again()) : "cube " + key;
        }

        Object load(long... keys) {
            Map<Long, Object> asked = new java.util.LinkedHashMap<>();
            for (long key : keys) {
                if (loaded(key)) continue;
                Object last = retries.lastTry(key);
                if (last != null) { asked.put(key, last); continue; }
                Object first = generate(key);
                if (askedAgain(first) != null && !stopped()) asked.put(key, first);
                else adopt(key, first);
            }
            if (!asked.isEmpty()) retries.run(asked);
            return cubes.get(keys[0]);
        }

        @Override public boolean stopped() { return closing; }
        @Override public void await(BooleanSupplier done) {
            if (now < 0) server.managedBlock(() -> done.getAsBoolean() || stopped());
            else while (!done.getAsBoolean() && !stopped()) { now += 1_000_000; while (server.pollTask()) { /* all */ } }
        }
        @Override public boolean loaded(long key) { return cubes.containsKey(key); }
        @Override public CompletableFuture<Object> attempt(long key) {
            CompletableFuture<Object> made = CompletableFuture.completedFuture(generate(key));
            running.add(made);
            return made;
        }
        @Override public void ended(long key, CompletableFuture<Object> attempt) { assertTrue(running.remove(attempt)); }
        @Override public Throwable askedAgain(Object result) {
            return result instanceof Throwable failure ? SyncRetries.find(failure, Again.class::isInstance) : null;
        }
        @Override public void adopt(long key, Object result) {
            adopted.add(result);
            if (!(result instanceof Throwable)) assertNull(cubes.put(key, result), "adopted once");
        }
        @Override public void gaveUp(long key, Object result) { gaveUp.add(key); }
    }

    @Test void aCubeAskedForAgainTwiceIsLoaded() {
        World world = new World(2, false);
        assertEquals("cube " + KEY, world.load(KEY));
        assertEquals(3, world.calls);
        assertTrue(world.log.isEmpty() && world.gaveUp.isEmpty());
    }

    @Test void theServersOwnTasksRunBetweenTries() {
        World world = new World(Integer.MAX_VALUE, false);
        // What the generator waits for is finished by a task of the server's own.
        world.server.tell(() -> world.again = 0);
        assertEquals("cube " + KEY, world.load(KEY));
        assertEquals(2, world.calls);
    }

    @Test void oneThatAlwaysAsksAgainEndsWithinTheLimitWithOneLine() {
        World world = new World(Integer.MAX_VALUE, false);
        long began = System.nanoTime();
        assertNull(world.load(KEY));
        long took = System.nanoTime() - began;
        // Some room for a busy machine; the clock below is exact.
        assertTrue(took < SyncRetries.LIMIT_NANOS + TimeUnit.SECONDS.toNanos(5), took + " ns");
        assertTrue(world.calls > 1 && world.calls <= SyncRetries.TRIES, world.calls + " tries");
        assertEquals(List.of(KEY), world.gaveUp);
        assertEquals(1, world.log.size());
        assertTrue(world.log.get(0).contains(CubeKey.toString(KEY)) && world.log.get(0).contains("still loading"), world.log.get(0));
    }

    @Test void noTryStartsPastTheLimit() {
        World world = new World(Integer.MAX_VALUE, true) {
            // Each try takes a while on this very thread.
            @Override Object generate(long key) {
                if (calls > 1) assertTrue(now < 300_000_000 + SyncRetries.LIMIT_NANOS, "began at " + now);
                now += 150_000_000;
                return super.generate(key);
            }
        };
        world.load(KEY, OTHER);
        assertEquals(List.of(KEY, OTHER), world.gaveUp);
        assertTrue(world.now <= 300_000_000 + SyncRetries.LIMIT_NANOS + 150_000_000, "ended at " + world.now);
    }

    @Test void loadsInARowShareTheLimit() {
        World world = new World(Integer.MAX_VALUE, true);
        for (int i = 0; i < 1000; i++) assertNull(world.load(CubeKey.pack(i, 0, 0)));
        // The thousand loads hold the thread for the one second and the tenth of it that came back meanwhile.
        assertTrue(world.now <= SyncRetries.LIMIT_NANOS * 12 / 10, "held for " + world.now);
        assertEquals(1, world.log.size(), "one line: " + world.log);
        world.now += SyncRetries.LIMIT_NANOS * SyncRetries.REFILL;
        world.again = 3;
        assertEquals("cube " + KEY, world.load(KEY), "the limit is there again after ten seconds");
        world.now += SyncRetries.LOG_EVERY_NANOS;
        world.again = Integer.MAX_VALUE;
        world.load(OTHER);
        assertEquals(2, world.log.size());
        assertTrue(world.log.get(1).contains("999 more since"), world.log.get(1));
    }

    @Test void aNestedLoadOfTheSameCubeGivesBothTheOneCube() {
        World world = new World(2, false);
        List<Object> nested = new ArrayList<>();
        world.server.tell(() -> nested.add(world.load(KEY)));
        Object outer = world.load(KEY);
        assertEquals("cube " + KEY, outer);
        assertEquals(1, nested.size());
        assertSame(outer, nested.get(0));
        assertEquals(1, world.adopted.size());
        assertTrue(world.log.isEmpty());
    }

    @Test void aNestedLoadEndsWithTheOuterOne() {
        World world = new World(Integer.MAX_VALUE, true);
        world.server.tell(() -> assertNull(world.load(OTHER)));
        assertNull(world.load(KEY));
        assertTrue(world.now <= SyncRetries.LIMIT_NANOS + 50_000_000, "held for " + world.now);
        assertEquals(Set.of(KEY, OTHER), new HashSet<>(world.gaveUp));
        assertEquals(1, world.log.size());
    }

    @Test void closingEndsTheWaitAtOnceAndNothingIsTriedAgain() {
        World world = new World(Integer.MAX_VALUE, true);
        world.server.tell(() -> world.closing = true);
        assertNull(world.load(KEY));
        assertEquals(1, world.calls);
        assertTrue(world.now <= 5_000_000, "ended at " + world.now);
        assertTrue(world.log.isEmpty() && world.gaveUp.isEmpty());
        // Once closing, the first try is all there is.
        assertNull(world.load(OTHER));
        assertEquals(2, world.calls);
    }

    @Test void anyOtherFailureIsNotTriedAgain() {
        World world = new World(1, false) {
            @Override Object generate(long key) { return super.generate(key) instanceof Throwable asked ? asked : new IllegalStateException("broken"); }
        };
        assertNull(world.load(KEY));
        // Once for the first, which asked, and once for the one that failed for good.
        assertEquals(2, world.calls);
        assertEquals(1, world.adopted.size());
        assertNull(world.load(OTHER));
        assertEquals(3, world.calls);
        assertTrue(world.log.isEmpty());
    }

    @Test void anAttemptStillRunningAtTheLimitIsLeftAndItsAnswerNeverUsed() {
        List<CompletableFuture<Object>> slow = new ArrayList<>();
        World world = new World(Integer.MAX_VALUE, true) {
            @Override public CompletableFuture<Object> attempt(long key) {
                CompletableFuture<Object> made = new CompletableFuture<>();
                slow.add(made);
                running.add(made);
                return made;
            }
        };
        assertNull(world.load(KEY));
        assertTrue(world.now <= SyncRetries.LIMIT_NANOS + 1_000_000, "held for " + world.now);
        assertEquals(1, slow.size());
        slow.get(0).complete("late");
        assertFalse(world.loaded(KEY));
        assertTrue(world.running.isEmpty() && world.adopted.isEmpty());
        assertEquals(List.of(KEY), world.gaveUp);
    }

    @Test void aNestedLoadOfACubeThatNeverComesLeavesGivingUpToTheOuterOne() {
        World world = new World(Integer.MAX_VALUE, true);
        List<Object> nested = new ArrayList<>();
        world.server.tell(() -> nested.add(world.load(KEY)));
        assertNull(world.load(KEY));
        assertEquals(1, nested.size());
        assertNull(nested.get(0));
        assertEquals(List.of(KEY), world.gaveUp, "one failure, not one of each load");
        assertEquals(1, world.log.size());
        assertTrue(world.now <= SyncRetries.LIMIT_NANOS + 50_000_000, "held for " + world.now);
        // Nor does the next line count it among those it did not tell of.
        world.now += SyncRetries.LIMIT_NANOS * SyncRetries.REFILL;
        world.load(OTHER);
        assertEquals(2, world.log.size());
        assertFalse(world.log.get(1).contains("more since"), world.log.get(1));
        assertEquals(List.of(KEY, OTHER), world.gaveUp);
    }

    /** The same from a load's first wait on, which is before it tries anything again. */
    @Test void aCubeALoadOnlyWaitsForYetIsThatOnesToGiveUp() {
        World world = new World(Integer.MAX_VALUE, true);
        var own = world.retries.own(List.of(KEY));
        assertEquals(java.util.Set.of(KEY), own);
        // A task in the wait loads the cube too, and uses up the time there is.
        assertNull(world.load(KEY));
        assertTrue(world.calls > 1, "it is tried again there");
        assertTrue(world.gaveUp.isEmpty() && world.log.isEmpty());
        int calls = world.calls;
        long began = world.now;
        world.retries.run(Map.of(KEY, new IllegalStateException("wrapped", new Again())), own);
        world.retries.release(own);
        assertEquals(List.of(KEY), world.gaveUp);
        assertEquals(1, world.log.size());
        assertTrue(world.now - began <= SyncRetries.LIMIT_NANOS / 2, world.now - began + " ns more");
        assertTrue(world.calls >= calls);
        assertNull(world.retries.lastTry(KEY));
        assertEquals(java.util.Set.of(KEY), world.retries.own(List.of(KEY)), "given back");
    }

    @Test void aFailureForGoodInANestedLoadIsTakenOnce() {
        World world = new World(1, true) {
            @Override Object generate(long key) { return super.generate(key) instanceof Throwable asked ? asked : new IllegalStateException("broken"); }
        };
        world.server.tell(() -> assertNull(world.load(KEY)));
        assertNull(world.load(KEY));
        assertEquals(2, world.calls, "the outer load does not try what the nested one found broken");
        assertEquals(1, world.adopted.size());
        assertTrue(world.log.isEmpty() && world.gaveUp.isEmpty());
        // Only for as long as that load: the next one is a new try.
        assertNull(world.load(KEY));
        assertEquals(3, world.calls);
    }

    @Test void theWorldsOfAServerShareTheLimitAndTheLine() {
        World one = new World(Integer.MAX_VALUE, true);
        World two = new World(one) {
            @Override public void await(BooleanSupplier done) { one.await(done); }
        };
        for (int i = 0; i < 20; i++) {
            assertNull(one.load(CubeKey.pack(i, 0, 0)));
            assertNull(two.load(CubeKey.pack(i, 0, 0)));
        }
        assertTrue(one.now <= SyncRetries.LIMIT_NANOS * 12 / 10, "held for " + one.now);
        assertEquals(1, one.log.size());
        assertTrue(two.log.isEmpty());
        assertEquals(20, two.gaveUp.size());
    }

    @Test void eachServerHasItsOwnLimit() {
        Object server = new Object(), other = new Object();
        assertSame(SyncRetries.Allowance.of(server, line -> { }), SyncRetries.Allowance.of(server, line -> { }));
        assertNotSame(SyncRetries.Allowance.of(server, line -> { }), SyncRetries.Allowance.of(other, line -> { }));
    }
}
