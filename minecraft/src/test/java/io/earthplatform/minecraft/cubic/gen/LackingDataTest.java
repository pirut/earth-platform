package io.earthplatform.minecraft.cubic.gen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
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
        tags = blocks.getTags().collect(java.util.stream.Collectors.toMap(p -> p.getFirst(), p -> p.getSecond().stream().toList()));
        var bound = new java.util.HashMap<>(tags);
        bound.put(BlockTags.DIRT, java.util.List.of(blocks.wrapAsHolder(Blocks.GRASS_BLOCK), blocks.wrapAsHolder(Blocks.DIRT)));
        blocks.bindTags(bound);
    }

    @AfterAll static void unbind() { BuiltInRegistries.BLOCK.bindTags(tags); }

    private static class Forest extends SurfaceGenerator {
        /** Near cover is made without data: counted up, and what was made so is used while {@link #stillGood}. */
        volatile boolean withoutData, treeless, stillGood = true;
        final java.util.concurrent.atomic.AtomicInteger near = new java.util.concurrent.atomic.AtomicInteger();
        volatile long lacked;
        /** The thread named "maker" waits here, inside what it is making, until {@link #go}. */
        final CountDownLatch reached = new CountDownLatch(1), go = new CountDownLatch(1);
        final ThreadLocal<Boolean> atOrigin = ThreadLocal.withInitial(() -> false);

        Forest() { super(5L, SurfacePacketFixtures.biomes(), RandomSource.create(5L)); }

        private Surface cover(int trees) {
            return new Surface(holder(SurfacePacketFixtures.biomes(), Biomes.FOREST), GRASS, DIRT, trees, 0, 0, 0, 0, false,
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
        trees.place(0, 60, 0, size - 1, 160, size - 1, giantsOnly, (x, y, z, state, kind) -> placed[0]++);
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
}
