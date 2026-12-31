package io.earthplatform.minecraft.cubic.gen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What is made while data is lacking, and what is kept of it. Forest on flat ground. */
class LackingDataTest {
    private static java.util.Map<net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block>,
            java.util.List<net.minecraft.core.Holder<net.minecraft.world.level.block.Block>>> tags;

    /** Giants stand on dirt only, and unit tests bind no block tags. */
    @BeforeAll static void boot() {
        SurfacePacketFixtures.biomes();
        var blocks = BuiltInRegistries.BLOCK;
        tags = io.earthplatform.minecraft.cubic.TestTags.held(blocks);
        var bound = new java.util.HashMap<>(tags);
        bound.put(BlockTags.DIRT, java.util.List.of(blocks.wrapAsHolder(Blocks.GRASS_BLOCK), blocks.wrapAsHolder(Blocks.DIRT)));
        blocks.bindTags(bound);
    }

    @AfterAll static void unbind() { io.earthplatform.minecraft.cubic.TestTags.restore(BuiltInRegistries.BLOCK, tags); }

    private static class Forest extends SurfaceGenerator {
        /** Near cover is made without data: counted up, and what was made so is used while {@link #stillGood}. */
        volatile boolean withoutData, treeless, stillGood = true;
        final java.util.concurrent.atomic.AtomicInteger near = new java.util.concurrent.atomic.AtomicInteger();
        volatile long lacked;
        /** The thread named "maker" waits here, inside what it is making, until {@link #go}. */
        final CountDownLatch reached = new CountDownLatch(1), go = new CountDownLatch(1);
        final ThreadLocal<Boolean> atOrigin = ThreadLocal.withInitial(() -> false);

        Forest() { super(5L, SurfacePacketFixtures.biomes(), RandomSource.create(5L)); }

        BlockState soil = GRASS;

        private Surface cover(int trees) {
            return new Surface(holder(SurfacePacketFixtures.biomes(), Biomes.FOREST), soil, DIRT, trees, 0, 0, 0, 0, false,
                    Tree.SEQUOIA);
        }

        private void hold() {
            if (!"maker".equals(Thread.currentThread().getName())) return;
            reached.countDown();
            try { go.await(); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        }

        /** The ground cannot be told from a lake for want of data. */
        volatile boolean flooded;
        @Override protected void ground(int x, int z, int[] out) {
            out[0] = flooded ? 66 : 70;
            out[1] = flooded ? 80 : DRY;
            if (flooded) lacked++;
        }
        @Override protected Surface surface(int x, int z, int ground, int water, int slope) { return cover(100); }
        @Override protected Surface placementSurface(int x, int z, int ground, int water, int slope) {
            atOrigin.set(x >> 4 == 0 && z >> 4 == 0);
            if (!treeless) return cover(100);
            lacked++;
            return cover(0);
        }
        @Override protected Surface nearSurface(int x, int z, int ground, int water, int slope) {
            if (near.incrementAndGet() == 1) hold();
            if (withoutData) lacked++;
            return cover(100);
        }
        @Override protected long lackMark() { return lacked; }
        @Override protected java.util.function.BooleanSupplier lackedSince(long mark) {
            if (lacked == mark) return null;
            if (atOrigin.get()) hold();
            return () -> stillGood;
        }
        @Override protected boolean customTrees() { return true; }
        @Override protected RegionalTrees.Species regionalTree(int x, int z, int y, Surface surface, Tree kind, long roll) {
            return RegionalTrees.Species.BOREAL_PINE;
        }
        @Override protected boolean giants(int x, int z) { return true; }
        @Override public String id() { return "test_forest"; }
        @Override public int seaLevel() { return 62; }
        @Override protected int shoreLevel() { return 62; }
        @Override protected boolean emeralds(int maxGround) { return false; }
    }

    /** How many tree blocks stand in a box of chunks from the origin. */
    private static int blocks(Trees trees, int size, boolean giantsOnly) {
        int[] placed = new int[1];
        trees.place(0, 60, 0, size - 1, 200, size - 1, giantsOnly, (x, y, z, state, kind) -> placed[0]++);
        return placed[0];
    }

    /** Starts a thread that waits for what the maker is making, then lets the maker finish. */
    private static void waitsFor(Forest forest, Thread maker, Runnable work) throws InterruptedException {
        Throwable[] thrown = new Throwable[1];
        var waiter = new Thread(() -> {
            try { work.run(); }
            catch (Throwable failure) { thrown[0] = failure; }
        }, "waiter");
        waiter.start();
        for (long began = System.nanoTime(); waiter.getState() != Thread.State.WAITING; Thread.sleep(5)) {
            assertTrue(System.nanoTime() - began < TimeUnit.SECONDS.toNanos(30), "never waited for the maker");
        }
        forest.go.countDown();
        waiter.join();
        maker.join();
        if (thrown[0] != null) throw new AssertionError(thrown[0]);
    }

    @Test void aColumnWaitedForIsMadeAgainWhenWhatItLackedHasCome() throws Exception {
        Forest forest = new Forest();
        forest.withoutData = true;
        var maker = new Thread(() -> forest.highestSurface(0, 0), "maker");
        maker.start();
        assertTrue(forest.reached.await(30, TimeUnit.SECONDS));
        // The host answers while the maker works: what it makes may not be used.
        forest.stillGood = false;
        waitsFor(forest, maker, () -> {
            forest.highestSurface(0, 0);
        });
        assertEquals(512, forest.near.get(), "made again by the waiter");
    }

    @Test void aTreeListWaitedForIsMadeAgainWhenWhatItLackedHasCome() throws Exception {
        Forest forest = new Forest();
        int grown = blocks(new Trees(forest), 16, false);
        assertTrue(grown > 0);
        Trees trees = new Trees(forest);
        forest.treeless = true;
        var maker = new Thread(() -> blocks(trees, 16, false), "maker");
        maker.start();
        assertTrue(forest.reached.await(30, TimeUnit.SECONDS));
        forest.treeless = false;
        forest.stillGood = false;
        int[] seen = new int[1];
        waitsFor(forest, maker, () -> seen[0] = blocks(trees, 16, false));
        assertEquals(grown, seen[0]);
    }

    @Test void heightsAndWaterReadWithoutTheirDataAreReadAnewOnceItIsThere() {
        // Asked about before the cube column is made, once it is made, and by its highest ground alone.
        for (int way = 0; way < 3; way++) {
            Forest forest = new Forest();
            forest.flooded = true;
            if (way == 1) forest.highestSurface(0, 0);
            if (way < 2) assertHeights(forest, 66, 80);
            assertEquals(66, forest.maxGround(0, 0));
            forest.flooded = false;
            forest.stillGood = false;
            assertHeights(forest, 70, SurfaceGenerator.DRY);
            assertEquals(70, forest.maxGround(0, 0), "way " + way);
        }
    }

    @Test void aKnownHeightIsNotToldOnceItsDataHasCome() {
        Forest forest = new Forest();
        forest.flooded = true;
        forest.highestSurface(0, 0);
        assertEquals(66, forest.surfaceYIfKnown(3, 3));
        forest.stillGood = false;
        assertEquals(CubeGenerator.UNKNOWN_Y, forest.surfaceYIfKnown(3, 3));
        forest.flooded = false;
        forest.highestSurface(0, 0);
        assertEquals(70, forest.surfaceYIfKnown(3, 3));
    }

    @Test void treesListedAgainStandOnTheGroundTheDataTells() {
        Forest forest = new Forest();
        Trees trees = new Trees(forest);
        forest.flooded = true;
        assertEquals(0, blocks(trees, 16, false), "none grow in a lake");
        forest.flooded = false;
        forest.stillGood = false;
        assertTrue(blocks(trees, 16, false) > 0);
    }

    private static void assertHeights(Forest forest, int ground, int water) {
        assertEquals(ground, forest.surfaceY(3, 3));
        assertEquals(water, forest.waterY(3, 3));
        assertEquals((long) ground << 32 | water & 0xFFFFFFFFL, forest.groundAndWater(3, 3));
    }

    @Test void giantsListedWithoutTheirDataAreListedAgainWithIt() {
        Forest forest = new Forest();
        int grown = blocks(new Trees(forest), 128, true);
        assertTrue(grown > 0, "no giant here");
        Trees trees = new Trees(forest);
        forest.treeless = true;
        assertEquals(0, blocks(trees, 128, true));
        forest.treeless = false;
        forest.stillGood = false;
        assertEquals(grown, blocks(trees, 128, true));
    }

    @Test void aStructuresBaseCubeMadeWithoutItsDataIsNotKept() {
        Forest forest = new Forest();
        forest.withoutData = true;
        var lacking = forest.structureCube(0, 4, 0);
        assertNotNull(lacking);
        forest.withoutData = false;
        forest.stillGood = false;
        var whole = forest.structureCube(0, 4, 0);
        assertNotSame(lacking, whole, "made again once the data is there");
        assertSame(whole, forest.structureCube(0, 4, 0), "and then kept");
    }

    /**
     * Ground whose western and eastern half wait for data of their own. Without it the ground is told otherwise. The
     * tests keep to the hook's word: once one says no it goes on saying so, and one that says yes notes the lack again.
     */
    private static final class Halves extends Forest {
        final java.util.concurrent.atomic.AtomicInteger read = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicIntegerArray come = new java.util.concurrent.atomic.AtomicIntegerArray(2);
        final ThreadLocal<java.util.List<Integer>> noted = ThreadLocal.withInitial(java.util.ArrayList::new);
        /** What is told as {ground, water} without the data and with it. */
        int[] without = {66, 80}, with = {70, DRY};
        /** After so many tests all the data comes; none by itself where negative. */
        final java.util.concurrent.atomic.AtomicInteger testsLeft = new java.util.concurrent.atomic.AtomicInteger(-1);
        volatile boolean failing;
        RegionalTrees.Species species = RegionalTrees.Species.BOREAL_PINE;
        /** The thread named "late" waits here, having found the data missing. */
        final CountDownLatch missed = new CountDownLatch(1),
                resume = new CountDownLatch(1);

        @Override protected void ground(int x, int z, int[] out) {
            if (failing) throw new IllegalStateException("no data");
            read.incrementAndGet();
            int half = (x & 15) >> 3;
            boolean there = come.get(half) != 0;
            if (!there) noted.get().add(half);
            if (!there && "late".equals(Thread.currentThread().getName())) {
                missed.countDown();
                try { resume.await(); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            }
            int[] told = there ? with : without;
            out[0] = told[0];
            out[1] = told[1];
        }
        @Override protected RegionalTrees.Species regionalTree(int x, int z, int y, Surface surface, Tree kind, long roll) { return species; }
        @Override protected long lackMark() { return noted.get().size(); }
        @Override protected java.util.function.BooleanSupplier lackedSince(long mark) {
            var all = noted.get();
            if (all.size() == mark) return null;
            var halves = new java.util.TreeSet<>(all.subList((int) mark, all.size()));
            return () -> {
                if (testsLeft.get() >= 0 && testsLeft.getAndDecrement() == 0) arrive();
                for (int half : halves) if (come.get(half) != 0) return false;
                noted.get().addAll(halves);
                return true;
            };
        }
        void arrive() { come.set(0, 1); come.set(1, 1); }
        long told(boolean there) {
            int[] told = there ? with : without;
            return (long) told[0] << 32 | told[1] & 0xFFFFFFFFL;
        }
        /** Every height of the chunk at the origin, asked in each way. */
        void askAll(long expected) {
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                assertEquals(expected, groundAndWater(x, z));
                assertEquals((int) (expected >> 32), surfaceY(x, z));
                assertEquals((int) (expected >> 32), surfaceYIfKnown(x, z));
                assertEquals((int) expected, waterY(x, z));
            }
        }
    }

    @Test void aChunkThatLacksDataIsWorkedOutOnceAndAnewOnceWhenItComes() {
        Halves heights = new Halves(), highest = new Halves();
        for (int i = 0; i < 1000; i++) {
            long mark = heights.lackMark();
            assertEquals(66, heights.surfaceY(3, 3));
            assertNotNull(heights.lackedSince(mark), "whoever uses it is told that it lacks data");
            mark = highest.lackMark();
            assertEquals(66, highest.maxGround(0, 0));
            assertNotNull(highest.lackedSince(mark));
        }
        assertEquals(1, heights.read.get());
        assertEquals(256, highest.read.get());
        for (int i = 0; i < 4; i++) heights.askAll(heights.told(false));
        assertEquals(256, heights.read.get());
        heights.arrive();
        highest.arrive();
        for (int i = 0; i < 1000; i++) assertEquals(70, highest.maxGround(0, 0));
        for (int i = 0; i < 4; i++) heights.askAll(heights.told(true));
        assertEquals(512, heights.read.get());
        assertEquals(512, highest.read.get());
        long mark = heights.lackMark();
        heights.askAll(heights.told(true));
        assertNull(heights.lackedSince(mark), "complete now");
    }

    @Test void oneTestStandsForAllThatAChunkLacks() {
        for (int later = 0; later < 2; later++) {
            Halves halves = new Halves();
            assertEquals(66, halves.surfaceY(3, 3));
            assertEquals(66, halves.surfaceY(12, 3));
            // Only one half's data comes, that of the height asked first or last.
            halves.come.set(later, 1);
            assertEquals(later == 0 ? 70 : 66, halves.surfaceY(3, 3));
            assertEquals(later == 0 ? 66 : 70, halves.surfaceY(12, 3));
            halves.arrive();
            halves.askAll(halves.told(true));
        }
    }

    @Test void aKnownHeightAskedBeforeItsColumnIsNotToldOnceItsDataHasCome() {
        Halves halves = new Halves();
        halves.surfaceY(3, 3);
        assertEquals(66, halves.surfaceYIfKnown(3, 3));
        halves.arrive();
        assertEquals(CubeGenerator.UNKNOWN_Y, halves.surfaceYIfKnown(3, 3));
        assertEquals(1, halves.read.get(), "asking what is known reads nothing");
    }

    @Test void threadsThatLackDifferentDataDoNotHideEachOthersLack() throws Exception {
        for (int before = 0; before < 2; before++) {
            Halves halves = new Halves();
            // An array that lacks the western data is there already, or both threads make one.
            if (before == 1) halves.surfaceY(5, 9);
            var late = new Thread(() -> halves.surfaceY(3, 3), "late");
            late.start();
            assertTrue(halves.missed.await(30, TimeUnit.SECONDS));
            assertEquals(66, halves.surfaceY(12, 3));
            halves.resume.countDown();
            late.join();
            halves.come.set(1, 1);
            assertEquals(70, halves.surfaceY(12, 3));
            assertEquals(66, halves.surfaceY(3, 3));
        }
    }

    @Test void twoThreadsKeepWhatTheyWorkOutAnew() throws Exception {
        for (int round = 0; round < 200; round++) {
            Halves halves = new Halves();
            halves.askAll(halves.told(false));
            halves.maxGround(0, 0);
            halves.read.set(0);
            var start = new java.util.concurrent.CyclicBarrier(2);
            Runnable asks = () -> {
                try { start.await(); }
                catch (Exception e) { throw new AssertionError(e); }
                for (int i = 0; i < 3; i++) {
                    halves.askAll(halves.told(true));
                    assertEquals(70, halves.maxGround(0, 0));
                }
            };
            halves.arrive();
            both(asks, asks);
            int read = halves.read.get();
            // Neither waits for the other, so at worst each works it out itself, as where nothing is lacking.
            assertTrue(read >= 512 && read <= 1024, read + " reads");
            halves.askAll(halves.told(true));
            assertEquals(70, halves.maxGround(0, 0));
            assertEquals(read, halves.read.get(), "kept, whichever came first");
        }
    }

    @Test void groundAndWaterBelongTogetherWhileTheDataComes() throws Exception {
        for (int round = 0; round < 200; round++) {
            Halves halves = new Halves();
            var come = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable asks = () -> {
                for (int i = 0; i < 6; i++) for (int at = 0; at < 256; at++) {
                    boolean there = come.get();
                    long told = halves.groundAndWater(at & 15, at >> 4);
                    if (there) assertEquals(halves.told(true), told);
                    else assertTrue(told == halves.told(true) || told == halves.told(false), Long.toHexString(told));
                }
            };
            both(asks, () -> {
                asks.run();
                halves.arrive();
                come.set(true);
                asks.run();
            });
            halves.askAll(halves.told(true));
        }
    }

    @Test void whatWasReadBeforeTheDataCameIsNotKeptAsComplete() throws Exception {
        for (int way = 0; way < 4; way++) {
            Halves halves = new Halves();
            boolean highest = way == 0;
            if (way == 3) halves.surfaceY(12, 3);
            var late = new Thread(() -> { if (highest) halves.maxGround(0, 0); else halves.surfaceY(3, 3); }, "late");
            late.start();
            assertTrue(halves.missed.await(30, TimeUnit.SECONDS));
            halves.arrive();
            // Another thread has read the whole chunk with its data, or nobody has.
            if (way == 1) halves.askAll(halves.told(true));
            halves.resume.countDown();
            late.join();
            assertEquals(70, halves.maxGround(0, 0));
            halves.askAll(halves.told(true));
        }
    }

    @Test void columnsMadeWithoutTheirDataKeepNoMoreHighestGroundsThanOthers() throws Exception {
        Forest forest = new Forest();
        forest.flooded = true;
        var field = SurfaceGenerator.class.getDeclaredField("lackingMaxGrounds");
        field.setAccessible(true);
        var kept = (java.util.Map<?, ?>) field.get(forest);
        int cap = io.earthplatform.geography.globe.MemoryPressure.scaled(32768), most = 0;
        for (int made = 0; made < cap + 500; made++) {
            assertEquals(66, forest.lowestGround(made & 255, made >> 8));
            most = Math.max(most, kept.size());
        }
        assertTrue(most > 0 && most <= cap + 1, most + " kept");
    }

    @Test void aReadThatFailsLeavesNoArrayBehind() throws Exception {
        Halves halves = new Halves();
        java.util.function.ToIntFunction<String> size = name -> {
            try {
                var field = SurfaceGenerator.class.getDeclaredField(name);
                field.setAccessible(true);
                Object kept = field.get(halves);
                return kept instanceof java.util.Map<?, ?> map ? map.size() : ((io.earthplatform.geography.globe.RotatingCache<?, ?>) kept).size();
            } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        };
        halves.failing = true;
        assertThrows(IllegalStateException.class, () -> halves.surfaceY(3, 3));
        assertEquals(0, size.applyAsInt("grounds") + size.applyAsInt("lackingGrounds"));
        halves.failing = false;
        halves.surfaceY(3, 3);
        assertEquals(1, size.applyAsInt("lackingGrounds"));
        halves.arrive();
        halves.failing = true;
        assertThrows(IllegalStateException.class, () -> halves.surfaceY(3, 3));
        assertEquals(0, size.applyAsInt("grounds") + size.applyAsInt("lackingGrounds"), "one whose data has come is dropped, not left behind");
    }

    @Test void treesAreJudgedByGroundAndWaterOfOneReading() {
        // Dry with the data and without it, but the ground of one reading lies under the water of the other.
        for (int turn = 0; turn < 2; turn++) for (int tests = 0; tests < 8; tests++) {
            Halves halves = halves(turn);
            halves.soil = SurfaceGenerator.GRASS;
            halves.wooded(3, 3);
            halves.testsLeft.set(tests);
            for (int i = 0; i < 8; i++) assertTrue(halves.wooded(3, 3), "turn " + turn + ", data after " + tests);
        }
        // A tree that wants dry ground on all sides, for each moment the data may come at.
        for (int turn = 0; turn < 2; turn++) {
            Halves never = halves(turn);
            int trees = blocks(new Trees(never), 16, false);
            assertTrue(trees > 0);
            for (int tests = 0; tests < 400; tests++) {
                Halves halves = halves(turn);
                halves.askAll(halves.told(false));
                halves.testsLeft.set(tests);
                assertEquals(trees, blocks(new Trees(halves), 16, false), "turn " + turn + ", data after " + tests);
            }
        }
    }

    private static Halves halves(int turn) {
        Halves halves = new Halves();
        halves.soil = Blocks.PACKED_MUD.defaultBlockState();
        halves.species = RegionalTrees.Species.RAINFOREST_CANOPY;
        int[] low = {70, SurfaceGenerator.DRY}, high = {90, 80};
        halves.without = turn == 0 ? low : high;
        halves.with = turn == 0 ? high : low;
        return halves;
    }

    private static void both(Runnable one, Runnable other) throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(one);
            var second = pool.submit(other);
            first.get(60, TimeUnit.SECONDS);
            second.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }
}
